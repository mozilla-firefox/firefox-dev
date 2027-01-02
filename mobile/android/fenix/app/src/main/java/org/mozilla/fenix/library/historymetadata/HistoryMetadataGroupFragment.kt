/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.fenix.library.historymetadata

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.VisibleForTesting
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import mozilla.components.lib.state.ext.flowScoped
import mozilla.components.lib.state.ext.observeAsComposableState
import mozilla.components.lib.state.helpers.StoreProvider.Companion.fragmentStore
import mozilla.components.support.base.feature.UserInteractionHandler
import mozilla.components.support.ktx.kotlin.toShortUrl
import mozilla.components.ui.widgets.withCenterAlignedButtons
import org.mozilla.fenix.HomeActivity
import org.mozilla.fenix.R
import org.mozilla.fenix.addons.showSnackBar
import org.mozilla.fenix.e2e.SystemInsetsPaddedFragment
import org.mozilla.fenix.ext.components
import org.mozilla.fenix.ext.hideToolbar
import org.mozilla.fenix.ext.requireComponents
import org.mozilla.fenix.ext.runIfFragmentIsAttached
import org.mozilla.fenix.library.history.History
import org.mozilla.fenix.library.historymetadata.controller.DefaultHistoryMetadataGroupController
import org.mozilla.fenix.library.historymetadata.controller.HistoryMetadataGroupController
import org.mozilla.fenix.library.historymetadata.interactor.DefaultHistoryMetadataGroupInteractor
import org.mozilla.fenix.library.historymetadata.interactor.HistoryMetadataGroupInteractor
import org.mozilla.fenix.library.historymetadata.ui.HistoryMetadataGroupScreen
import org.mozilla.fenix.pbmlock.registerForVerification
import org.mozilla.fenix.pbmlock.verifyUser
import org.mozilla.fenix.theme.FirefoxTheme
import org.mozilla.fenix.utils.allowUndo

/** Displays a list of history metadata items for a history metadata search group. */
class HistoryMetadataGroupFragment : Fragment(), UserInteractionHandler, SystemInsetsPaddedFragment {

    @VisibleForTesting internal lateinit var historyMetadataGroupStore: HistoryMetadataGroupFragmentStore
    private lateinit var controller: HistoryMetadataGroupController
    private lateinit var interactor: HistoryMetadataGroupInteractor

    private val args by navArgs<HistoryMetadataGroupFragmentArgs>()
    private val verificationResultLauncher: ActivityResultLauncher<Intent> =
        registerForVerification(onVerified = ::onPrivateAccessVerified)

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val historyItems = args.historyMetadataItems.filterIsInstance<History.Metadata>()
        historyMetadataGroupStore =
            fragmentStore(
                    HistoryMetadataGroupFragmentState(
                        items = historyItems,
                        pendingDeletionItems = requireContext().components.appStore.state.pendingDeletionHistoryItems,
                    )
                ) {
                    HistoryMetadataGroupFragmentStore(it)
                }
                .value

        controller =
            DefaultHistoryMetadataGroupController(
                historyStorage = requireComponents.core.historyStorage,
                browserStore = requireComponents.core.store,
                appStore = requireComponents.appStore,
                store = historyMetadataGroupStore,
                browsingModeManager = (requireActivity() as HomeActivity).browsingModeManager,
                addTabUseCase = requireComponents.useCases.tabsUseCases.addTab,
                selectOrAddUseCase = requireComponents.useCases.tabsUseCases.selectOrAddTab,
                fenixBrowserUseCases = requireComponents.useCases.fenixBrowserUseCases,
                navController = findNavController(),
                settings = requireComponents.settings,
                shareUseCases = requireComponents.useCases.shareUseCases,
                scope = CoroutineScope(Dispatchers.IO),
                searchTerm = args.title,
                requestPrivateAccess = ::requestPrivateAccess,
                deleteSnackbar = ::deleteSnackbar,
                promptDeleteAll = ::promptDeleteAll,
                allDeletedSnackbar = ::allDeletedSnackbar,
            )
        interactor = DefaultHistoryMetadataGroupInteractor(controller)

        return content {
            FirefoxTheme {
                val state = historyMetadataGroupStore.observeAsComposableState { it }.value
                HistoryMetadataGroupScreen(title = args.title, state = state, interactor = interactor)
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        requireContext().components.appStore.flowScoped(viewLifecycleOwner, Dispatchers.Main) { flow ->
            flow
                .map { state -> state.pendingDeletionHistoryItems }
                .collect { items ->
                    historyMetadataGroupStore.dispatch(
                        HistoryMetadataGroupFragmentAction.UpdatePendingDeletionItems(pendingDeletionItems = items)
                    )
                }
        }

        historyMetadataGroupStore.flowScoped(viewLifecycleOwner, Dispatchers.Main) { flow ->
            flow
                .map { state -> state.selectedItems.size }
                .distinctUntilChanged()
                .collect { selectedItemCount ->
                    requireActivity().title =
                        if (selectedItemCount == 0) {
                            args.title
                        } else {
                            getString(R.string.history_multi_select_title, selectedItemCount)
                        }
                }
        }
    }

    override fun onResume() {
        super.onResume()
        hideToolbar()
    }

    override fun onDetach() {
        super.onDetach()
        activity?.title = getString(R.string.app_name)
    }

    override fun onBackPressed(): Boolean = interactor.onBackPressed(historyMetadataGroupStore.state.selectedItems)

    private fun requestPrivateAccess() {
        verifyUser(fallbackVerification = verificationResultLauncher, onVerified = ::onPrivateAccessVerified)
    }

    private fun onPrivateAccessVerified() {
        controller.handlePrivateAccessVerified()
    }

    private fun deleteSnackbar(
        items: Set<History.Metadata>,
        undo: suspend (items: Set<History.Metadata>) -> Unit,
        delete: (Set<History.Metadata>) -> suspend (context: Context) -> Unit,
    ) {
        CoroutineScope(Dispatchers.IO)
            .allowUndo(
                requireView(),
                settings = requireComponents.settings,
                getSnackBarMessage(items),
                getString(R.string.snackbar_deleted_undo),
                {
                    undo.invoke(items)
                },
                delete(items),
            )
    }

    private fun promptDeleteAll() {
        if (
            childFragmentManager.findFragmentByTag(DeleteAllConfirmationDialogFragment.TAG)
                as? DeleteAllConfirmationDialogFragment != null
        ) {
            return
        }

        DeleteAllConfirmationDialogFragment(interactor, args.title)
            .show(
                childFragmentManager,
                DeleteAllConfirmationDialogFragment.TAG,
            )
    }

    @Suppress("FragmentViewAccessInRunIfFragmentIsAttached") // Bug 2099143
    private fun allDeletedSnackbar() {
        runIfFragmentIsAttached {
            showSnackBar(
                requireView(),
                getString(R.string.delete_history_group_snackbar),
            )
        }
    }

    private fun getSnackBarMessage(historyItems: Set<History.Metadata>): String {
        val historyItem = historyItems.first()
        return String.format(
            requireContext().getString(R.string.history_delete_single_item_snackbar),
            historyItem.url.toShortUrl(requireComponents.publicSuffixList),
        )
    }

    internal class DeleteAllConfirmationDialogFragment(
        private val interactor: HistoryMetadataGroupInteractor,
        private val groupName: String,
    ) : DialogFragment() {
        override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
            MaterialAlertDialogBuilder(requireContext())
                .setMessage(
                    String.format(
                        getString(R.string.delete_all_history_group_prompt_message),
                        groupName,
                    )
                )
                .setNegativeButton(R.string.delete_history_group_prompt_cancel) { dialog: DialogInterface, _ ->
                    dialog.cancel()
                }
                .setPositiveButton(R.string.delete_history_group_prompt_allow) { dialog: DialogInterface, _ ->
                    interactor.onDeleteAllConfirmed()
                    dialog.dismiss()
                }
                .create()
                .withCenterAlignedButtons()

        companion object {
            const val TAG = "DELETE_CONFIRMATION_DIALOG_FRAGMENT"
        }
    }
}

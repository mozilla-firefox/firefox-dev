/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "DownloadPlatform.h"
#include "nsNetUtil.h"
#include "nsString.h"
#include "nsINestedURI.h"
#include "nsIProtocolHandler.h"
#include "nsIURI.h"
#include "nsIFile.h"
#include "xpcpublic.h"

#include "mozilla/dom/Promise.h"
#include "mozilla/Preferences.h"

#define PREF_BDM_ADDTORECENTDOCS "browser.download.manager.addToRecentDocs"

#ifdef XP_WIN
#  include <shlobj.h>
#  include <urlmon.h>
#  include "nsILocalFileWin.h"
#  include "WinTaskbar.h"
#  include "WinUtils.h"
#endif

#ifdef XP_MACOSX
#  include <CoreFoundation/CoreFoundation.h>
#  include "../../../xpcom/io/CocoaFileUtils.h"
#endif

#ifdef MOZ_WIDGET_GTK
#  include <gtk/gtk.h>
#endif

using namespace mozilla;
using dom::Promise;

DownloadPlatform* DownloadPlatform::gDownloadPlatformService = nullptr;

NS_IMPL_ISUPPORTS(DownloadPlatform, mozIDownloadPlatform);

DownloadPlatform* DownloadPlatform::GetDownloadPlatform() {
  if (!gDownloadPlatformService) {
    gDownloadPlatformService = new DownloadPlatform();
  }

  NS_ADDREF(gDownloadPlatformService);

  return gDownloadPlatformService;
}

#ifdef MOZ_WIDGET_GTK
static void gio_set_metadata_done(GObject* source_obj, GAsyncResult* res,
                                  [[maybe_unused]] gpointer user_data) {
  GError* err = nullptr;
  g_file_set_attributes_finish(G_FILE(source_obj), res, nullptr, &err);
  if (err) {
#  ifdef DEBUG
    NS_DebugBreak(NS_DEBUG_WARNING, "Set file metadata failed: ", err->message,
                  __FILE__, __LINE__);
#  endif
    g_error_free(err);
  }
}
#endif

#ifdef XP_MACOSX
// Caller is responsible for freeing any result (CF Create Rule)
CFURLRef CreateCFURLFromNSIURI(nsIURI* aURI) {
  nsAutoCString spec;
  if (aURI) {
    aURI->GetSpec(spec);
  }

  CFStringRef urlStr = ::CFStringCreateWithCString(
      kCFAllocatorDefault, spec.get(), kCFStringEncodingUTF8);
  if (!urlStr) {
    return nullptr;
  }

  CFURLRef url = ::CFURLCreateWithString(kCFAllocatorDefault, urlStr, nullptr);

  ::CFRelease(urlStr);

  return url;
}
#endif

#ifdef XP_WIN
static void AddToRecentDocs(nsIFile* aTarget, nsAutoString& aPath) {
  nsString modelId;
  if (mozilla::widget::WinTaskbar::GetAppUserModelID(modelId)) {
    nsCOMPtr<nsIURI> uri;
    if (NS_SUCCEEDED(NS_NewFileURI(getter_AddRefs(uri), aTarget)) && uri) {
      nsCString spec;
      if (NS_SUCCEEDED(uri->GetSpec(spec))) {
        IShellItem2* psi = nullptr;
        if (SUCCEEDED(
                SHCreateItemFromParsingName(NS_ConvertASCIItoUTF16(spec).get(),
                                            nullptr, IID_PPV_ARGS(&psi)))) {
          SHARDAPPIDINFO info = {psi, modelId.get()};
          ::SHAddToRecentDocs(SHARD_APPIDINFO, &info);
          psi->Release();
          return;
        }
      }
    }
  }

  ::SHAddToRecentDocs(SHARD_PATHW, aPath.get());
}
#endif

nsresult DownloadPlatform::DownloadDone(nsIFile* aTarget, bool aIsPrivate) {
  nsAutoString path;
  if (!aTarget || NS_FAILED(aTarget->GetPath(path))) {
    return NS_OK;
  }
  // On Windows and Gtk, add the download to the system's "recent documents"
  // list, with a pref to disable.
  if (!aIsPrivate && Preferences::GetBool(PREF_BDM_ADDTORECENTDOCS)) {
#ifdef XP_WIN
    AddToRecentDocs(aTarget, path);
#elif defined(MOZ_WIDGET_GTK)
    GtkRecentManager* manager = gtk_recent_manager_get_default();
    gchar* uri =
        g_filename_to_uri(NS_ConvertUTF16toUTF8(path).get(), nullptr, nullptr);
    if (uri) {
      gtk_recent_manager_add_item(manager, uri);
      g_free(uri);
    }
#endif
  }
#ifdef XP_MACOSX
  // On OS X, make the downloads stack bounce.
  CFStringRef observedObject = ::CFStringCreateWithCString(
      kCFAllocatorDefault, NS_ConvertUTF16toUTF8(path).get(),
      kCFStringEncodingUTF8);
  CFNotificationCenterRef center = ::CFNotificationCenterGetDistributedCenter();
  ::CFNotificationCenterPostNotification(
      center, CFSTR("com.apple.DownloadFileFinished"), observedObject, nullptr,
      TRUE);
  ::CFRelease(observedObject);
#endif
  return NS_OK;
}

nsresult DownloadPlatform::MaybeWriteDownloadOriginInformation(
    nsIFile* aTargetFile, nsIURI* aSourceUrl,
    [[maybe_unused]] nsIReferrerInfo* aReferrerInfo,
    [[maybe_unused]] bool aIsPrivate, JSContext* aCx, dom::Promise** aPromise) {
  NS_ENSURE_ARG(aCx);
  NS_ENSURE_ARG(aPromise);
  NS_ENSURE_ARG(aTargetFile);
  NS_ENSURE_ARG(aSourceUrl);

  nsIGlobalObject* globalObject =
      xpc::NativeGlobal(JS::CurrentGlobalOrNull(aCx));
  if (NS_WARN_IF(!globalObject)) {
    return NS_ERROR_FAILURE;
  }

  ErrorResult result;
  RefPtr domPromise = dom::Promise::Create(globalObject, result);
  if (NS_WARN_IF(result.Failed())) {
    return result.StealNSResult();
  }
  NS_IF_ADDREF(*aPromise = domPromise);
#if defined(XP_WIN)
  RefPtr mozPromise = widget::WinUtils::MaybeWriteFileZoneId(
      aTargetFile, aSourceUrl, aReferrerInfo, !aIsPrivate);
  MOZ_ASSERT(mozPromise);
  mozPromise->Then(
      GetCurrentSerialEventTarget(), __func__,
      [domPromise](bool aSuccess) { domPromise->MaybeResolve(aSuccess); },
      [domPromise](nsresult aRv) { domPromise->MaybeReject(aRv); });
#elif defined(XP_MACOSX)
  nsAutoString path;
  nsresult rv = aTargetFile->GetPath(path);
  if (NS_FAILED(rv)) {
    domPromise->MaybeReject(rv);
    return NS_OK;
  }
  if (aIsPrivate || path.IsEmpty()) {
    // Not an error but nothing was written.
    domPromise->MaybeResolve(false);
    return NS_OK;
  }
  // Add OS X origin and referrer file metadata
  nsCOMPtr<nsIURI> referrer;
  nsAutoCString referrerSpec;
  if (aReferrerInfo &&
      NS_SUCCEEDED(aReferrerInfo->GetComputedReferrerSpec(referrerSpec))) {
    NS_NewURI(getter_AddRefs(referrer), referrerSpec);
  }

  bool isFromWeb = IsURLPossiblyFromWeb(aSourceUrl);
  nsCOMPtr<nsIURI> source(aSourceUrl);
  CFStringRef pathCFStr = ::CFStringCreateWithCharacters(
      kCFAllocatorDefault, (const UniChar*)path.get(), path.Length());
  if (!pathCFStr) {
    domPromise->MaybeReject(NS_ERROR_OUT_OF_MEMORY);
    return NS_OK;
  }
  rv = NS_DispatchBackgroundTask(
      NS_NewRunnableFunction(
          "DownloadPlatform::MaybeWriteDownloadOriginInformation",
          [pathCFStr, isFromWeb, source, referrer, domPromise]() mutable {
            CFURLRef sourceCFURL = CreateCFURLFromNSIURI(source);
            CFURLRef referrerCFURL = CreateCFURLFromNSIURI(referrer);

            CocoaFileUtils::AddOriginMetadataToFile(pathCFStr, sourceCFURL,
                                                    referrerCFURL);
            CocoaFileUtils::AddQuarantineMetadataToFile(
                pathCFStr, sourceCFURL, referrerCFURL, isFromWeb);
            ::CFRelease(pathCFStr);
            if (sourceCFURL) {
              ::CFRelease(sourceCFURL);
            }
            if (referrerCFURL) {
              ::CFRelease(referrerCFURL);
            }

            DebugOnly<nsresult> resolveRv =
                NS_DispatchToMainThread(NS_NewRunnableFunction(
                    "DownloadPlatform::"
                    "MaybeWriteDownloadOriginInformationResolve",
                    [domPromise = std::move(domPromise)]() {
                      domPromise->MaybeResolve(true);
                    }));
            MOZ_ASSERT(NS_SUCCEEDED(resolveRv));
            // In non-debug builds, if we've for some reason failed to
            // dispatch a runnable to the main thread to resolve the
            // Promise, then it's unlikely we can reject it either. At
            // that point, the Promise is going to remain in pending
            // limbo until its global goes away.
          }),
      NS_DISPATCH_EVENT_MAY_BLOCK);
  if (NS_FAILED(rv)) {
    ::CFRelease(pathCFStr);
    domPromise->MaybeReject(rv);
  }
#elif defined(MOZ_WIDGET_GTK)
  nsAutoString path;
  nsresult rv = aTargetFile->GetPath(path);
  if (NS_FAILED(rv)) {
    domPromise->MaybeReject(rv);
    return NS_OK;
  }
  if (aIsPrivate) {
    // Private window should not leak URI to the system (Bug 1535950)
    domPromise->MaybeResolve(false);
    return NS_OK;
  }
  // Use GIO to store the source URI for later display in the file manager.
  nsAutoCString sourceUri;
  rv = aSourceUrl->GetSpec(sourceUri);
  if (NS_FAILED(rv)) {
    domPromise->MaybeReject(rv);
    return NS_OK;
  }
  GFile* gio_file = g_file_new_for_path(NS_ConvertUTF16toUTF8(path).get());
  GFileInfo* file_info = g_file_info_new();
  g_file_info_set_attribute_string(file_info, "metadata::download-uri",
                                   sourceUri.get());
  // TODO(emilio): we should probably hold the promise until
  // gio_set_metadata_done returns...
  g_file_set_attributes_async(gio_file, file_info, G_FILE_QUERY_INFO_NONE,
                              G_PRIORITY_DEFAULT, nullptr,
                              gio_set_metadata_done, nullptr);
  g_object_unref(file_info);
  g_object_unref(gio_file);
  domPromise->MaybeResolve(true);
#else
  // Not an error but nothing was written.
  domPromise->MaybeResolve(false);
#endif
  return NS_OK;
}

// Check if a URI is likely to be web-based, by checking its URI flags.
// If in doubt (e.g. if anything fails during the check) claims things
// are from the web.
bool DownloadPlatform::IsURLPossiblyFromWeb(nsIURI* aURI) {
  nsCOMPtr<nsIIOService> ios = do_GetIOService();
  nsCOMPtr<nsIURI> uri = aURI;
  if (!ios) {
    return true;
  }

  while (uri) {
    // We're not using NS_URIChainHasFlags because we're checking for *any* of 3
    // flags to be present on *all* of the nested URIs, which it can't do.
    uint32_t flags;
    nsresult rv = ios->GetDynamicProtocolFlags(uri, &flags);
    if (NS_FAILED(rv)) {
      return true;
    }
    // If not dangerous to load, not a UI resource and not a local file,
    // assume this is from the web:
    if (!(flags & nsIProtocolHandler::URI_DANGEROUS_TO_LOAD) &&
        !(flags & nsIProtocolHandler::URI_IS_UI_RESOURCE) &&
        !(flags & nsIProtocolHandler::URI_IS_LOCAL_FILE)) {
      return true;
    }
    // Otherwise, check if the URI is nested, and if so go through
    // the loop again:
    nsCOMPtr<nsINestedURI> nestedURI = do_QueryInterface(uri);
    uri = nullptr;
    if (nestedURI) {
      rv = nestedURI->GetInnerURI(getter_AddRefs(uri));
      if (NS_FAILED(rv)) {
        return true;
      }
    }
  }
  return false;
}

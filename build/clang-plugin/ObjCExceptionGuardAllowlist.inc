/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

// Functions that violate the Objective C exception guard policy (bug 1693392)
// and that the objc-exception-guard check ignores until they are fixed. Do not
// add new entries.
//
// ALLOW("path relative to the top source directory", "qualified name")
ALLOW("widget/uikit/EventDispatcher.mm", "lambda in (anonymous namespace)::SwiftCallbackDelegate::OnError")
ALLOW("widget/uikit/EventDispatcher.mm", "lambda in (anonymous namespace)::SwiftCallbackDelegate::OnSuccess")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::Activate")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::Detach")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::DispatchToEmbedder")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::HasEmbedderListener")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::Shutdown")
ALLOW("widget/uikit/EventDispatcher.mm", "mozilla::widget::EventDispatcher::~EventDispatcher")
ALLOW("widget/uikit/IOSBridge.mm", "nsIOSBridge::GetDispatcherByName")
ALLOW("widget/uikit/IOSBridge.mm", "nsIOSBridge::nsIOSBridge")
ALLOW("widget/uikit/nsAppShell.mm", "nsAppShell::Run")
ALLOW("widget/uikit/nsAppShell.mm", "nsAppShell::~nsAppShell")
ALLOW("widget/uikit/nsLookAndFeel.mm", "nsLookAndFeel::EnsureInit")
ALLOW("widget/uikit/nsLookAndFeel.mm", "nsLookAndFeel::NativeGetColor")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::BackingScaleFactor")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Create")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Destroy")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::DoResize")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::GetNativeData")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Invalidate")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Move")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Resize")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::SetBackgroundColor")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::SetFocus")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::Show")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::SuspendAsyncCATransactions")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::TearDownView")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::UnsuspendAsyncCATransactions")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::WidgetToScreenOffset")
ALLOW("widget/uikit/nsWindow.mm", "nsWindow::~nsWindow")

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "IOSBridge.h"
#include "nsObjCExceptions.h"

#import "mozilla/widget/GeckoViewSupport.h"

#include "mozilla/widget/EventDispatcher.h"

using namespace mozilla::widget;

/* Implementation file */
NS_IMPL_ISUPPORTS(nsIOSBridge, nsIGeckoViewEventDispatcher, nsIGeckoViewBridge)

nsIOSBridge::nsIOSBridge() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  auto dispatcher = mozilla::MakeRefPtr<mozilla::widget::EventDispatcher>();
  dispatcher->Attach([GetSwiftRuntime() runtimeDispatcher]);
  dispatcher->Activate();
  mEventDispatcher = dispatcher;

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsIOSBridge::GetDispatcherByName(const char* aName,
                                 nsIGeckoViewEventDispatcher** aResult) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  mozilla::AssertIsOnMainThread();
  auto dispatcher = mozilla::MakeRefPtr<mozilla::widget::EventDispatcher>();
  dispatcher->Attach([GetSwiftRuntime() dispatcherByName:aName]);
  dispatcher->Activate();
  dispatcher.forget(aResult);
  return NS_OK;

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

nsIOSBridge::~nsIOSBridge() = default;

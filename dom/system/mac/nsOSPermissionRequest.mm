/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "nsOSPermissionRequest.h"

#include "mozilla/dom/Promise.h"
#include "nsCocoaUtils.h"
#include "nsObjCExceptions.h"

using namespace mozilla;

using mozilla::dom::Promise;

NS_IMETHODIMP
nsOSPermissionRequest::GetAudioCapturePermissionState(uint16_t* aAudio) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  MOZ_ASSERT(aAudio);
  return nsCocoaUtils::GetAudioCapturePermissionState(*aAudio);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsOSPermissionRequest::GetVideoCapturePermissionState(uint16_t* aVideo) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  MOZ_ASSERT(aVideo);
  return nsCocoaUtils::GetVideoCapturePermissionState(*aVideo);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsOSPermissionRequest::GetScreenCapturePermissionState(uint16_t* aScreen) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  MOZ_ASSERT(aScreen);
  return nsCocoaUtils::GetScreenCapturePermissionState(*aScreen);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsOSPermissionRequest::RequestVideoCapturePermission(JSContext* aCx,
                                                     Promise** aPromiseOut) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  RefPtr<Promise> promiseHandle;
  nsresult rv = GetPromise(aCx, promiseHandle);
  if (NS_FAILED(rv)) {
    return rv;
  }

  rv = nsCocoaUtils::RequestVideoCapturePermission(promiseHandle);
  promiseHandle.forget(aPromiseOut);
  return rv;

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsOSPermissionRequest::RequestAudioCapturePermission(JSContext* aCx,
                                                     Promise** aPromiseOut) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  RefPtr<Promise> promiseHandle;
  nsresult rv = GetPromise(aCx, promiseHandle);
  if (NS_FAILED(rv)) {
    return rv;
  }

  rv = nsCocoaUtils::RequestAudioCapturePermission(promiseHandle);
  promiseHandle.forget(aPromiseOut);
  return rv;

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

NS_IMETHODIMP
nsOSPermissionRequest::MaybeRequestScreenCapturePermission() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  return nsCocoaUtils::MaybeRequestScreenCapturePermission();

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

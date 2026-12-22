/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "MetalDeviceManager.h"

#import <Metal/Metal.h>

#include "nsObjCExceptions.h"

namespace mozilla::wr {

Maybe<uint64_t> MetalDeviceManager::GetSystemDefaultDeviceRegistryId() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  id<MTLDevice> device = MTLCreateSystemDefaultDevice();
  if (!device) {
    return Nothing();
  }

  const uint64_t registryID = device.registryID;
  [device release];
  return Some(registryID);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

}  // namespace mozilla::wr

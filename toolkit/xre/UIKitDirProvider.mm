/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include <Foundation/Foundation.h>

#include "UIKitDirProvider.h"
#include "nsObjCExceptions.h"

bool GetUIKitDirectory(bool aLocal, nsACString& aUserDir) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  NSSearchPathDirectory directory =
      aLocal ? NSCachesDirectory : NSApplicationSupportDirectory;
  NSArray* paths =
      NSSearchPathForDirectoriesInDomains(directory, NSUserDomainMask, YES);
  if ([paths count] == 0) {
    return false;
  }
  aUserDir = [[paths objectAtIndex:0] UTF8String];
  return true;

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

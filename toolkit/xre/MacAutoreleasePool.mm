/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "MacAutoreleasePool.h"
#include "nsDebug.h"
#include "nsObjCExceptions.h"

#import <Foundation/Foundation.h>

using mozilla::MacAutoreleasePool;

MacAutoreleasePool::MacAutoreleasePool() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  mPool = [[NSAutoreleasePool alloc] init];
  NS_ASSERTION(mPool != nullptr, "failed to create pool, objects will leak");

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

MacAutoreleasePool::~MacAutoreleasePool() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  [mPool release];

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

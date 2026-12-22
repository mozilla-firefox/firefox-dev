// Copyright (c) 2008 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

#include "base/scoped_nsautorelease_pool.h"

#import <Foundation/Foundation.h>

#include "base/logging.h"
#include "nsObjCExceptions.h"

namespace base {

ScopedNSAutoreleasePool::ScopedNSAutoreleasePool()
    : autorelease_pool_(nullptr) {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  autorelease_pool_ = [[NSAutoreleasePool alloc] init];
  DCHECK(autorelease_pool_);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

ScopedNSAutoreleasePool::~ScopedNSAutoreleasePool() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  [autorelease_pool_ drain];

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

// Cycle the internal pool, allowing everything there to get cleaned up and
// start anew.
void ScopedNSAutoreleasePool::Recycle() {
  NS_OBJC_BEGIN_TRY_ABORT_BLOCK;

  [autorelease_pool_ drain];
  autorelease_pool_ = [[NSAutoreleasePool alloc] init];
  DCHECK(autorelease_pool_);

  NS_OBJC_END_TRY_ABORT_BLOCK;
}

}  // namespace base

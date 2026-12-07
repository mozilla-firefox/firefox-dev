/* -*- Mode: C++; tab-width: 2; indent-tabs-mode: nil; c-basic-offset: 2 -*- */
/* vim: set ts=2 et sw=2 tw=80: */
/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#include "BatchedPerfMetrics.h"

#include <algorithm>

#include "mozilla/AppShutdown.h"
#include "mozilla/glean/AccessibleMetrics.h"
#include "nsThreadUtils.h"

namespace mozilla::a11y {

// The longest time a submission waits for the main thread to become idle.
static constexpr uint32_t kSubmitIdleTimeoutMs = 5000;

template <typename Function>
static void SubmitWhenIdle(Function aSubmit) {
  // An idle task may never run once shutdown has started, so submit now.
  if (AppShutdown::IsShutdownImpending() ||
      NS_FAILED(NS_DispatchToCurrentThreadQueue(
          NS_NewRunnableFunction("a11y::BatchedPerfMetrics::Submit", aSubmit),
          kSubmitIdleTimeoutMs, EventQueuePriority::Idle))) {
    aSubmit();
  }
}

BatchedPerfMetrics::~BatchedPerfMetrics() {
  if (std::all_of(mTotals.begin(), mTotals.end(),
                  [](const TimeDuration& aTotal) { return aTotal.IsZero(); })) {
    return;
  }
  SubmitWhenIdle([totals = mTotals]() {
    for (size_t i = 0; i < kCount; ++i) {
      if (!totals[i].IsZero()) {
        Accumulate(static_cast<Index>(i), totals[i]);
      }
    }
  });
}

/* static */
void BatchedPerfMetrics::SubmitSingle(Index aIndex, TimeDuration aDuration) {
  SubmitWhenIdle([aIndex, aDuration]() { Accumulate(aIndex, aDuration); });
}

/* static */
void BatchedPerfMetrics::Accumulate(Index aIndex, TimeDuration aDuration) {
  switch (aIndex) {
#define A11Y_BATCHED_ACCUMULATE(perfStatsMetric, gleanMetric)  \
  case perfStatsMetric:                                        \
    glean::a11y::gleanMetric.AccumulateRawDuration(aDuration); \
    return;
    FOR_EACH_A11Y_BATCHED_PERF_METRIC(A11Y_BATCHED_ACCUMULATE)
#undef A11Y_BATCHED_ACCUMULATE
    case kCount:
      break;
  }
  MOZ_ASSERT_UNREACHABLE("Not a batched metric");
}

}  // namespace mozilla::a11y

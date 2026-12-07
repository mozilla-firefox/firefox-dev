/* -*- Mode: C++; tab-width: 2; indent-tabs-mode: nil; c-basic-offset: 2 -*- */
/* vim: set ts=2 et sw=2 tw=80: */
/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

#ifndef mozilla_a11y_BatchedPerfMetrics_h_
#define mozilla_a11y_BatchedPerfMetrics_h_

#include <array>
#include <cstddef>

#include "mozilla/Attributes.h"
#include "mozilla/PerfStats.h"
#include "mozilla/TimeStamp.h"
#include "nsISupportsImpl.h"

namespace mozilla::a11y {

// The accessibility PerfStats metrics that are also reported to Glean, with
// the name of the matching metric in accessible/metrics.yaml.
#define FOR_EACH_A11Y_BATCHED_PERF_METRIC(MACRO)                           \
  MACRO(A11Y_DoInitialUpdate, perf_do_initial_update)                      \
  MACRO(A11Y_AccessibilityServiceInit, perf_accessibility_service_init)    \
  MACRO(A11Y_ProcessQueuedCacheUpdate, perf_process_queued_cache_update)   \
  MACRO(A11Y_SendCache, perf_send_cache)                                   \
  MACRO(A11Y_RecvCache, perf_recv_cache)                                   \
  MACRO(A11Y_WillRefresh, perf_will_refresh)                               \
  MACRO(A11Y_ContentRemovedNode, perf_content_removed_node)                \
  MACRO(A11Y_ContentRemovedAcc, perf_content_removed_acc)                  \
  MACRO(A11Y_PruneOrInsertSubtree, perf_prune_or_insert_subtree)           \
  MACRO(A11Y_ShowEvent, perf_show_event)                                   \
  MACRO(A11Y_ProcessShowEvent, perf_process_show_event)                    \
  MACRO(A11Y_CoalesceMutationEvents, perf_coalesce_mutation_events)        \
  MACRO(A11Y_ProcessHideEvent, perf_process_hide_event)                    \
  MACRO(A11Y_CoalesceEvents, perf_coalesce_events)                         \
  MACRO(A11Y_ShutdownChildrenInSubtree, perf_shutdown_children_in_subtree) \
  MACRO(A11Y_PlatformShowHideEvent, perf_platform_show_hide_event)

/**
 * Totals the time a document spends in each batched metric.
 *
 * Several of these metrics are in hot code, where a Glean accumulation per
 * call is too costly. Instead, each document adds its timings here and the
 * totals are given to Glean once, from an idle task, when the last reference
 * to this object goes away. Documents drop their reference when they shut
 * down.
 */
class BatchedPerfMetrics final {
 public:
  NS_INLINE_DECL_REFCOUNTING(BatchedPerfMetrics)

  BatchedPerfMetrics() = default;

  template <PerfStats::Metric N>
  void Add(TimeDuration aDuration) {
    constexpr Index index = ToIndex(N);
    static_assert(index != kCount,
                  "Metric is not in FOR_EACH_A11Y_BATCHED_PERF_METRIC");
    mTotals[index] += aDuration;
  }

  /**
   * Gives one timing to Glean from an idle task, for code that runs once per
   * process instead of once per document.
   */
  template <PerfStats::Metric N>
  static void SubmitSingle(TimeDuration aDuration) {
    constexpr Index index = ToIndex(N);
    static_assert(index != kCount,
                  "Metric is not in FOR_EACH_A11Y_BATCHED_PERF_METRIC");
    SubmitSingle(index, aDuration);
  }

 private:
  enum Index : size_t {
#define A11Y_BATCHED_INDEX(perfStatsMetric, gleanMetric) perfStatsMetric,
    FOR_EACH_A11Y_BATCHED_PERF_METRIC(A11Y_BATCHED_INDEX)
#undef A11Y_BATCHED_INDEX
        kCount
  };

  static constexpr Index ToIndex(PerfStats::Metric aMetric) {
#define A11Y_BATCHED_TO_INDEX(perfStatsMetric, gleanMetric) \
  if (aMetric == PerfStats::Metric::perfStatsMetric) {      \
    return perfStatsMetric;                                 \
  }
    FOR_EACH_A11Y_BATCHED_PERF_METRIC(A11Y_BATCHED_TO_INDEX)
#undef A11Y_BATCHED_TO_INDEX
    return kCount;
  }

  ~BatchedPerfMetrics();

  static void SubmitSingle(Index aIndex, TimeDuration aDuration);
  static void Accumulate(Index aIndex, TimeDuration aDuration);

  std::array<TimeDuration, kCount> mTotals{};
};

/**
 * Times a scope for the PerfStats metric N, as
 * PerfStats::AutoMetricRecording does, and adds the duration to aMetrics.
 * aMetrics may be null, for example when the document is shut down. Then this
 * costs the same as PerfStats::AutoMetricRecording. The caller keeps aMetrics
 * alive for the scope.
 */
template <PerfStats::Metric N>
class MOZ_RAII AutoBatchedPerfMetric final {
 public:
  explicit AutoBatchedPerfMetric(BatchedPerfMetrics* aMetrics)
      : mMetrics(aMetrics) {
    if (mMetrics || PerfStats::IsCollecting(N)) {
      mStart = TimeStamp::Now();
    }
  }

  ~AutoBatchedPerfMetric() {
    if (mStart.IsNull()) {
      return;
    }
    TimeDuration duration = TimeStamp::Now() - mStart;
    PerfStats::RecordMeasurement(N, duration);
    if (mMetrics) {
      mMetrics->Add<N>(duration);
    }
  }

  AutoBatchedPerfMetric(const AutoBatchedPerfMetric&) = delete;
  AutoBatchedPerfMetric& operator=(const AutoBatchedPerfMetric&) = delete;

 private:
  BatchedPerfMetrics* const MOZ_NON_OWNING_REF mMetrics;
  TimeStamp mStart;
};

/**
 * Times a scope for the PerfStats metric N and gives the duration to Glean on
 * its own, for code that runs once per process.
 */
template <PerfStats::Metric N>
class MOZ_RAII AutoSingleBatchedPerfMetric final {
 public:
  AutoSingleBatchedPerfMetric() : mStart(TimeStamp::Now()) {}

  ~AutoSingleBatchedPerfMetric() {
    TimeDuration duration = TimeStamp::Now() - mStart;
    PerfStats::RecordMeasurement(N, duration);
    BatchedPerfMetrics::SubmitSingle<N>(duration);
  }

  AutoSingleBatchedPerfMetric(const AutoSingleBatchedPerfMetric&) = delete;
  AutoSingleBatchedPerfMetric& operator=(const AutoSingleBatchedPerfMetric&) =
      delete;

 private:
  TimeStamp mStart;
};

}  // namespace mozilla::a11y

#endif

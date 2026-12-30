/*
 * Copyright (C) Photon Vision.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <deque>

namespace wpi {
namespace tsp {

/**
 * Picks the offset between two clocks from ping-pongs, by trusting the one with
 * the quickest round trip.
 *
 * One ping-pong's offset is wrong by at most half its round trip, and by that
 * much if all of the delay is in one direction. A busy network delays many
 * pings in a row, all in the same direction, so their median is wrong too. The
 * quickest recent ping-pong isn't. An older one loses trust slowly, because the
 * two clocks don't run at exactly the same speed.
 *
 * All times are in nanoseconds.
 */
class ClockOffsetFilter {
 public:
  /** How many ping-pongs are remembered: two minutes at one a second. */
  static constexpr size_t kSamples = 120;
  /** How far the clocks may drift apart, in nanoseconds per second. */
  static constexpr int64_t kDrift = 100'000;
  /** Slack before two ping-pongs count as contradicting each other. */
  static constexpr int64_t kStep = 1'000'000;

  /**
   * Add a ping-pong.
   *
   * @param localTime when the pong arrived, on the local clock
   * @param offset server time minus local time, by this ping-pong
   * @param roundTrip from sending the ping to receiving the pong
   * @return the best offset now
   */
  int64_t Calculate(int64_t localTime, int64_t offset, int64_t roundTrip) {
    // Both can't be right if they differ by more than their possible errors:
    // one of the clocks was set, and what came before says nothing anymore
    if (!m_samples.empty()) {
      const Sample& best = Best(localTime);
      if (std::abs(offset - best.offset) >
          roundTrip / 2 + Error(best, localTime) + kStep) {
        m_samples.clear();
      }
    }

    m_samples.push_back({localTime, offset, roundTrip});
    if (m_samples.size() > kSamples) {
      m_samples.pop_front();
    }
    return Best(localTime).offset;
  }

  /** The most that the best offset can be wrong by now. */
  int64_t MaxError(int64_t localTime) const {
    return m_samples.empty() ? 0 : Error(Best(localTime), localTime);
  }

 private:
  struct Sample {
    int64_t localTime;
    int64_t offset;
    int64_t roundTrip;
  };

  /** The most this sample's offset can be wrong by now. */
  static int64_t Error(const Sample& s, int64_t now) {
    return s.roundTrip / 2 + (now - s.localTime) / 1'000'000 * kDrift / 1'000;
  }

  const Sample& Best(int64_t now) const {
    return *std::min_element(m_samples.begin(), m_samples.end(),
                             [now](const Sample& a, const Sample& b) {
                               return Error(a, now) < Error(b, now);
                             });
  }

  std::deque<Sample> m_samples;
};

}  // namespace tsp
}  // namespace wpi

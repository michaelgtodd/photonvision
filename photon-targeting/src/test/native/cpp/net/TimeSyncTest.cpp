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

#include <cstdint>
#include <cstdlib>

#include <catch2/catch_test_macros.hpp>
#include <net/ClockOffsetFilter.h>
#include <net/TimeSyncClient.h>
#include <net/TimeSyncServer.h>
#include <wpi/hal/HAL.h>
#include <wpi/util/print.hpp>

TEST_CASE("TimeSyncProtocolTest Smoketest", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  TimeSyncServer server{5812};
  TimeSyncClient client{"127.0.0.1", 5812, 100ms};

  server.Start();
  client.Start();

  for (int i = 0; i < 10; i++) {
    std::this_thread::sleep_for(100ms);
    TimeSyncClient::Metadata m = client.GetMetadata();
    wpi::util::println("Offset={} rtt={}", m.offset, m.rtt2);
  }

  server.Stop();
}

TEST_CASE("TimeSyncClientTest CalculateZero", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  // GIVEN a fresh client
  TimeSyncClient client{"127.0.0.1", 5812, 100ms};

  // AND a ping-pong sent with no delay
  // client -> server -> client
  uint64_t ping_client_time{100};
  uint64_t pong_server_time{100};
  uint64_t pong_client_time{100};

  // setup our ping/pong packets
  TspPing ping{.version = 1, .message_id = 1, .client_time = ping_client_time};
  TspPong pong{ping, pong_server_time};

  // WHEN we update statistics
  client.UpdateStatistics(pong_client_time, ping, pong);

  // THEN the statistics will reflect no delay
  CHECK(0 == client.GetMetadata().offset);
  CHECK(0 == client.GetMetadata().rtt2);
  CHECK(1u == client.GetMetadata().pongsReceived);
  CHECK(pong_client_time == client.GetMetadata().lastPongTime);
}

TEST_CASE("TimeSyncClientTest CalculateZeroOffset", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  // GIVEN a fresh client
  TimeSyncClient client{"127.0.0.1", 5812, 100ms};

  // AND a ping-pong sent with 10ms delay each way
  // client -> server -> client
  uint64_t ping_client_time{100};
  uint64_t pong_server_time{110};
  uint64_t pong_client_time{120};

  // setup our ping/pong packets
  TspPing ping{.version = 1, .message_id = 1, .client_time = ping_client_time};
  TspPong pong{ping, pong_server_time};

  // WHEN we update statistics
  client.UpdateStatistics(pong_client_time, ping, pong);

  // THEN the statistics will reflect no offset, and the expected rtt2
  // (client-to-client) latency
  CHECK(0 == client.GetMetadata().offset);
  CHECK(20 == client.GetMetadata().rtt2);
  CHECK(1u == client.GetMetadata().pongsReceived);
  CHECK(pong_client_time == client.GetMetadata().lastPongTime);
}

TEST_CASE("TimeSyncClientTest CalculateZeroRtt", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  // GIVEN a fresh client
  TimeSyncClient client{"127.0.0.1", 5812, 100ms};

  // AND a ping-pong sent with no delay
  // client -> server -> client
  uint64_t ping_client_time{100};
  uint64_t pong_server_time{123};
  uint64_t pong_client_time{100};

  // setup our ping/pong packets
  TspPing ping{.version = 1, .message_id = 1, .client_time = ping_client_time};
  TspPong pong{ping, pong_server_time};

  // WHEN we update statistics
  client.UpdateStatistics(pong_client_time, ping, pong);

  // THEN the statistics will reflect the expected 23ms offset
  CHECK(23 == client.GetMetadata().offset);
  CHECK(0 == client.GetMetadata().rtt2);
  CHECK(1u == client.GetMetadata().pongsReceived);
  CHECK(pong_client_time == client.GetMetadata().lastPongTime);
}

TEST_CASE("TimeSyncClientTest CalculateBoth", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  // GIVEN a fresh client
  TimeSyncClient client{"127.0.0.1", 5812, 100ms};

  // AND a ping-pong sent with no delay
  // client -> server -> client
  int64_t offset{-234};
  int64_t network_latency{23};

  uint64_t ping_client_time{100};
  uint64_t pong_server_time{ping_client_time + offset + network_latency};
  uint64_t pong_client_time{ping_client_time + 2 * network_latency};

  // setup our ping/pong packets
  TspPing ping{.version = 1, .message_id = 1, .client_time = ping_client_time};
  TspPong pong{ping, pong_server_time};

  // WHEN we update statistics
  client.UpdateStatistics(pong_client_time, ping, pong);

  // THEN the statistics will reflect the expected latency and RTT
  CHECK(offset == client.GetMetadata().offset);
  CHECK(network_latency * 2 == client.GetMetadata().rtt2);
  CHECK(1u == client.GetMetadata().pongsReceived);
  CHECK(pong_client_time == client.GetMetadata().lastPongTime);
}

TEST_CASE("ClockOffsetFilterTest Busy network", "[timesync]") {
  wpi::tsp::ClockOffsetFilter filter;
  constexpr int64_t second{1'000'000'000};
  constexpr int64_t ms{1'000'000};

  // GIVEN clocks that drift apart by 40 us a second, and quick ping-pongs
  int64_t trueOffset{18 * second};
  int64_t now{0};
  auto pingPong = [&](int64_t there, int64_t back) {
    now += second;
    trueOffset += 40'000;
    int64_t roundTrip = there + back;
    int64_t measured = trueOffset + there - roundTrip / 2;
    return std::abs(filter.Calculate(now, measured, roundTrip) - trueOffset);
  };
  for (int i = 0; i < 40; i++) {
    CHECK(pingPong(ms / 4, ms / 4) < ms / 10);
  }

  // WHEN pongs are 25 ms late for longer than half of 30 seconds
  // THEN the offset only drifts, instead of being 12.5 ms wrong
  for (int i = 0; i < 25; i++) {
    CHECK(pingPong(ms / 4, 25 * ms) < 11 * ms / 10);
  }

  // AND the first quick ping-pong puts it right
  CHECK(pingPong(ms / 4, ms / 4) < ms / 10);
  CHECK(filter.MaxError(now) == ms / 4);
  CHECK(filter.MaxError(now + 10 * second) == ms / 4 + ms);
}

TEST_CASE("ClockOffsetFilterTest Clock set", "[timesync]") {
  wpi::tsp::ClockOffsetFilter filter;
  constexpr int64_t second{1'000'000'000};
  constexpr int64_t ms{1'000'000};

  for (int i = 1; i <= 40; i++) {
    CHECK(filter.Calculate(i * second, 7 * second, ms / 2) == 7 * second);
  }

  // WHEN the server's clock is set, THEN one ping-pong is enough, even a slow
  // one
  CHECK(filter.Calculate(41 * second, 2 * second, 4 * ms) == 2 * second);
}

TEST_CASE("TimeSyncProtocolTest Starts with a burst", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  TimeSyncServer server{5813};
  server.Start();
  // pings only once in 10 s after the burst
  TimeSyncClient client{"127.0.0.1", 5813, 10s};
  client.Start();
  std::this_thread::sleep_for(2s);

  TimeSyncClient::Metadata m = client.GetMetadata();
  CHECK(m.pingsSent == 8u);
  CHECK(m.pongsReceived > 0u);
  CHECK(std::abs(m.offset) <= m.maxError);

  client.Stop();
  server.Stop();
}

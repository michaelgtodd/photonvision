/*
 * MIT License
 *
 * Copyright (c) PhotonVision
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

#include <string>
#include <vector>

#include <catch2/catch_test_macros.hpp>
#include <catch2/matchers/catch_matchers_floating_point.hpp>
#include <net/TimeSyncClient.h>
#include <net/TimeSyncServer.h>
#include <photon/PhotonCamera.h>
#include <photon/PhotonPoseEstimator.h>
#include <photon/simulation/PhotonCameraSim.h>
#include <wpi/fields/fields.hpp>
#include <wpi/hal/HAL.h>
#include <wpi/nt/NetworkTableInstance.hpp>
#include <wpi/simulation/AlertSim.hpp>
#include <wpi/util/deprecated.hpp>

// Ignore GetLatestResult warnings
WPI_IGNORE_DEPRECATED

TEST_CASE("TimeSyncProtocolTest Smoketest", "[timesync]") {
  using namespace wpi::tsp;
  using namespace std::chrono_literals;

  // start a server implicitly
  photon::PhotonCamera camera{"camera"};

  TimeSyncClient client{"127.0.0.1", 5810, 100ms};
  client.Start();

  for (int i = 0; i < 10; i++) {
    std::this_thread::sleep_for(100ms);
    TimeSyncClient::Metadata m = client.GetMetadata();

    // give us time to warm up
    if (i > 5) {
      CHECK(m.rtt2 > 0);
      CHECK(m.pongsReceived > 0);
    }
  }

  client.Stop();
}

TEST_CASE("PhotonCameraTest Alerts", "[photonlib]") {
  // GIVEN a local-only NT instance
  auto inst = wpi::nt::NetworkTableInstance::GetDefault();
  inst.StopClient();
  inst.StopServer();
  inst.StartLocal();

  const std::string cameraName = "foobar";

  // AND a PhotonCamera that is disconnected
  photon::PhotonCamera camera(inst, cameraName);
  CHECK_FALSE(camera.IsConnected());
  std::string disconnectedCameraString =
      "PhotonCamera '" + cameraName + "' is disconnected.";

  // TODO: Replace this when getActive is upstreamed to wpilib
  auto getActiveAlerts = []() {
    auto infos = wpi::sim::AlertSim::GetAll();

    std::erase_if(infos, [](const wpi::sim::AlertSim::AlertInfo& info) {
      return !info.isActive();
    });

    return infos;
  };

  // Loop to hit cases past first iteration
  for (int i = 0; i < 10; i++) {
    // WHEN we update the camera
    camera.GetAllUnreadResults();

    // The alert state will be set (hard-coded here)
    auto alerts = getActiveAlerts();
    CHECK(std::any_of(alerts.begin(), alerts.end(),
                      [&disconnectedCameraString](
                          const wpi::sim::AlertSim::AlertInfo& alert) {
                        return alert.text == disconnectedCameraString;
                      }));

    std::this_thread::sleep_for(std::chrono::milliseconds(20));
  }

  // GIVEN a simulated camera
  photon::PhotonCameraSim sim(&camera);
  // AND a result with a timeSinceLastPong in the past
  photon::PhotonPipelineMetadata metadata{3, 1, 2, 10LL * 1000000000};
  photon::PhotonPipelineResult noPongResult{
      metadata, std::vector<photon::PhotonTrackedTarget>{}, std::nullopt};

  // Loop to hit cases past first iteration
  for (int i = 0; i < 10; i++) {
    // AND a PhotonCamera with a "new" result
    sim.SubmitProcessedFrame(noPongResult);
    // WHEN we update the camera
    camera.GetAllUnreadResults();

    // THEN the camera isn't disconnected
    auto alerts = getActiveAlerts();
    CHECK(std::none_of(alerts.begin(), alerts.end(),
                       [&disconnectedCameraString](
                           const wpi::sim::AlertSim::AlertInfo& alert) {
                         return alert.text == disconnectedCameraString;
                       }));

    // AND the alert string looks like a timesync warning
    CHECK(1 == std::count_if(
                   alerts.begin(), alerts.end(),
                   [](const wpi::sim::AlertSim::AlertInfo& alert) {
                     return alert.text.find(
                                "is not connected to the TimeSyncServer") !=
                            std::string::npos;
                   }));

    std::this_thread::sleep_for(std::chrono::milliseconds(20));
  }
}

TEST_CASE("PhotonCameraTest result timestamp is the capture time",
          "[photonlib]") {
  auto inst = wpi::nt::NetworkTableInstance::GetDefault();
  inst.StopClient();
  inst.StopServer();
  inst.StartLocal();

  photon::PhotonCamera camera(inst, "timestamps");
  photon::PhotonCameraSim sim(&camera);
  photon::PhotonPoseEstimator estimator(
      wpi::fields::GetField(wpi::fields::FieldId::DEFAULT_FIELD), {});

  // An empty result has no time
  CHECK(camera.GetLatestResult().GetTimestamp() < 0_s);

  // GIVEN a frame captured at 1.000 s and published at 1.030 s
  std::vector<photon::TargetCorner> corners(4);
  photon::PhotonPipelineResult sent{
      photon::PhotonPipelineMetadata{1, 1'000'000'000, 1'030'000'000, 0},
      std::vector<photon::PhotonTrackedTarget>{photon::PhotonTrackedTarget{
          0.0, 0.0, 1.0, 0.0, 1, -1, -1.f, wpi::math::Transform3d{},
          wpi::math::Transform3d{}, 0.1, corners, corners}},
      std::nullopt};
  sim.SubmitProcessedFrame(sent, 1'030'000'000);

  auto check = [&](const photon::PhotonPipelineResult& result) {
    CHECK_THAT(result.GetTimestamp().value(),
               Catch::Matchers::WithinAbs(1.0, 1e-9));
    CHECK_THAT(result.GetLatency().value(),
               Catch::Matchers::WithinAbs(30.0, 1e-9));

    auto pose = estimator.EstimateLowestAmbiguityPose(result);
    REQUIRE(pose);
    CHECK_THAT(pose->timestamp.value(), Catch::Matchers::WithinAbs(1.0, 1e-9));
  };

  // THEN every way of reading it gives the time of capture
  auto unread = camera.GetAllUnreadResults();
  REQUIRE(unread.size() == 1);
  check(unread[0]);
  check(camera.GetLatestResult());

  // AND reading it again later gives the same time
  std::this_thread::sleep_for(std::chrono::milliseconds(20));
  check(camera.GetLatestResult());
}

TEST_CASE("PhotonCameraTest simulated result has a capture time",
          "[photonlib]") {
  photon::PhotonCamera camera("simtimestamps");
  photon::PhotonCameraSim sim(&camera);

  auto before = wpi::Timer::GetMonotonicTimestamp();
  auto result = sim.Process(30_ms, wpi::math::Pose3d{}, {});
  auto after = wpi::Timer::GetMonotonicTimestamp();

  CHECK(result.GetTimestamp() >= before - 30_ms - 1_us);
  CHECK(result.GetTimestamp() <= after - 30_ms + 1_us);
  CHECK_THAT(result.GetLatency().value(),
             Catch::Matchers::WithinAbs(30.0, 1e-6));
}

WPI_UNIGNORE_DEPRECATED

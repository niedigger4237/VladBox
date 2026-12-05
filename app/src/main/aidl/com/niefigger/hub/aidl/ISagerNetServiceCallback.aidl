package com.niefigger.hub.aidl;

import com.niefigger.hub.aidl.SpeedDisplayData;
import com.niefigger.hub.aidl.TrafficData;

oneway interface ISagerNetServiceCallback {
  void stateChanged(int state, String profileName, String msg, long sessionId, long eventAt);
  void missingPlugin(String profileName, String pluginName);
  void cbSpeedUpdate(in SpeedDisplayData stats);
  void cbTrafficUpdate(in TrafficData stats);
  void cbSelectorUpdate(long id);
  void serviceControlChanged(in long[] snapshot);
}

package com.niefigger.hub.aidl;

import com.niefigger.hub.aidl.IHubServiceCallback;

interface IHubService {
  int getState();
  String getProfileName();

  void registerCallback(in IHubServiceCallback cb, int id);
  oneway void unregisterCallback(in IHubServiceCallback cb);

  int urlTest();
  // -1 rejected, 0 unmanaged group, 1 switched, 2 service restart requested.
  int selectManagedOutbound(long sessionId, String group, String tag);
  long getSelectorSessionId();
  // Empty when the running member cannot be verified for a read-only probe.
  String getSelectorProbeTag(long sessionId, long profileId);
  // Presentation metadata only; never serialize full beans or credentials.
  String getDashboardProfiles(long sessionId);
  // Self-measured PSS, or -1 if unavailable / same process as caller.
  long getServicePssBytes();
  // Recent actual speed samples: timestamp/rx/tx triples for the requested session.
  long[] getDashboardTrafficHistory(long sessionId);
  // Atomic state ordinal, active session ID and monotonic event watermark.
  long[] getDashboardSessionState();
  // Read-only counter sources for one generated chain in the current session.
  String getChainStatisticsPlan(long sessionId, long profileId);
  // Current managed chain, including hot selector switches; 0 if unavailable.
  long getActiveChainProfileId(long sessionId);
  // Atomic Android state, observed native health, monotonic watermark. No root command.
  long[] getServiceControlSnapshot();
  // Bounded, redacted local protocol snapshot; no connection or routing changes.
  String getLocalSessionDiagnostics(long sessionId);
}

#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#ifdef NF_REAL_ASTERISKD
#include "asteriskd.h"
#else
/* Standalone fallback: the production build tests the pinned real header. */
enum asteriskd_phase {
    ASTERISKD_PHASE_VALIDATING, ASTERISKD_PHASE_ACQUIRING,
    ASTERISKD_PHASE_STARTING, ASTERISKD_PHASE_APPLYING_RULES,
    ASTERISKD_PHASE_RUNNING, ASTERISKD_PHASE_STOPPING,
    ASTERISKD_PHASE_STOPPED, ASTERISKD_PHASE_FAILED,
    ASTERISKD_PHASE_PAUSED, ASTERISKD_PHASE_COUNT
};
#define ASTERISKD_MAX_WIFI_SSID_BYTES 32U
#define ASTERISKD_MAX_WIFI_IDENTIFIERS 64U
struct asteriskd_cron_expression {
    uint64_t minutes;
    uint32_t hours, days_of_month;
    uint16_t months;
    uint8_t days_of_week;
    bool any_day_of_month, any_day_of_week;
};
struct asteriskd_wifi_identity {
    bool has_ssid;
    unsigned char ssid[ASTERISKD_MAX_WIFI_SSID_BYTES];
    size_t ssid_length;
    bool has_bssid;
    uint8_t bssid[6U];
};
struct asteriskd_wifi_ssid_config {
    unsigned char bytes[ASTERISKD_MAX_WIFI_SSID_BYTES];
    uint8_t length;
};
struct asteriskd_wifi_rule_config {
    bool enabled;
    struct asteriskd_wifi_ssid_config ssids[ASTERISKD_MAX_WIFI_IDENTIFIERS];
    size_t ssid_count;
    uint8_t bssids[ASTERISKD_MAX_WIFI_IDENTIFIERS][6U];
    size_t bssid_count;
};
struct asteriskd_service_control_config {
    bool enabled;
    struct { bool enabled; struct asteriskd_cron_expression start, stop; } schedule;
    struct { bool enabled; struct asteriskd_wifi_rule_config connect_start, connect_stop, disconnect_start, disconnect_stop; } wifi;
    struct { bool enabled, lock_start, lock_stop, unlock_start, unlock_stop; } keyguard;
};
enum asteriskd_wifi_transition {
    ASTERISKD_WIFI_TRANSITION_BASELINE_CONNECTED,
    ASTERISKD_WIFI_TRANSITION_BASELINE_DISCONNECTED,
    ASTERISKD_WIFI_TRANSITION_CONNECTED,
    ASTERISKD_WIFI_TRANSITION_ROAMED,
    ASTERISKD_WIFI_TRANSITION_DISCONNECTED
};
#endif
#include "decision.h"
#include "policy.h"

static void snapshot_tests(void) {
    struct asteriskd_service_control_config policy = {0};
    policy.enabled = true;
    policy.schedule.enabled = true;
    policy.schedule.start.minutes = 1U;
    uint64_t fingerprint = nf_policy_fingerprint(&policy);
    assert(fingerprint == nf_policy_fingerprint(&policy));
    policy.schedule.start.minutes = 2U;
    assert(fingerprint != nf_policy_fingerprint(&policy));
    policy.schedule.start.minutes = 1U;
    policy.keyguard.lock_stop = true;
    assert(fingerprint != nf_policy_fingerprint(&policy));
    policy.keyguard.lock_stop = false;
    policy.wifi.connect_start.ssid_count = 1U;
    policy.wifi.connect_start.ssids[0].length = 1U;
    policy.wifi.connect_start.ssids[0].bytes[0] = 'a';
    uint64_t wifi_hash = nf_policy_fingerprint(&policy);
    policy.wifi.connect_start.ssids[0].bytes[0] = 'b';
    assert(wifi_hash != nf_policy_fingerprint(&policy));

    struct nf_policy_snapshot old = {0}, restored;
    old.captured = 1000U; old.evaluated = 950U; old.fingerprint = fingerprint;
    old.wifi_known = old.connected = old.keyguard_known = old.locked = true;
    old.wifi.has_ssid = old.wifi.has_bssid = true;
    old.wifi.ssid_length = 32U;
    for (size_t i = 0; i < 32U; ++i) old.wifi.ssid[i] = (unsigned char)(i+128U);
    for (size_t i = 0; i < 6U; ++i) old.wifi.bssid[i] = (unsigned char)i;
    char wire[NF_POLICY_HEX+1U];
    assert(nf_policy_encode(&old, wire));
    assert(strlen(wire) == 130U);
    assert(nf_policy_decode(wire, 1120U, &restored));
    assert(restored.captured == old.captured && restored.evaluated == old.evaluated);
    assert(restored.fingerprint == fingerprint && !restored.desired);
    assert(restored.wifi_known && restored.connected && restored.keyguard_known && restored.locked);
    assert(restored.wifi.has_ssid && restored.wifi.has_bssid && restored.wifi.ssid_length == 32U);
    assert(memcmp(restored.wifi.ssid, old.wifi.ssid, 32U) == 0);
    assert(memcmp(restored.wifi.bssid, old.wifi.bssid, 6U) == 0);
    assert(!nf_policy_decode(wire, 1121U, &restored));
    assert(!nf_policy_decode(wire, 999U, &restored));
    wire[0] = 'g';
    assert(!nf_policy_decode(wire, 1000U, &restored));
    old.desired = true;
    assert(nf_policy_encode(&old, wire));
    assert(nf_policy_decode(wire, 1000U, &restored) && restored.desired);
    wire[1] = '2';
    assert(!nf_policy_decode(wire, 1000U, &restored));
    old.evaluated = 1001U;
    assert(!nf_policy_encode(&old, wire));
    assert(nf_policy_wifi_transition(false, false) == ASTERISKD_WIFI_TRANSITION_BASELINE_DISCONNECTED);
    assert(nf_policy_wifi_transition(false, true) == ASTERISKD_WIFI_TRANSITION_CONNECTED);
    assert(nf_policy_wifi_transition(true, false) == ASTERISKD_WIFI_TRANSITION_DISCONNECTED);
    assert(nf_policy_wifi_transition(true, true) == ASTERISKD_WIFI_TRANSITION_ROAMED);
}


#ifdef NF_REAL_ASTERISKD
/* Exercise the real upstream Service Control state machine with transferred
 * baselines, not a parallel policy implementation. */
static void policy_replay_tests(void) {
    struct asteriskd_service_control_config policy = {0};
    struct asteriskd_service_control_runtime rt;
    struct asteriskd_wifi_identity wifi = {0};
    wifi.has_ssid = true; wifi.ssid_length = 1; wifi.ssid[0] = 'a';
    policy.enabled = policy.wifi.enabled = true;
    policy.wifi.connect_stop.enabled = true;
    policy.wifi.connect_stop.ssid_count = 1;
    policy.wifi.connect_stop.ssids[0].length = 1;
    policy.wifi.connect_stop.ssids[0].bytes[0] = 'a';
    policy.wifi.disconnect_start.enabled = true;
    policy.wifi.disconnect_start.ssid_count = 1;
    policy.wifi.disconnect_start.ssids[0].length = 1;
    policy.wifi.disconnect_start.ssids[0].bytes[0] = 'a';
    asteriskd_service_control_init(&rt, &policy, true, 1000);
    assert(asteriskd_service_control_on_wifi(&rt, ASTERISKD_WIFI_TRANSITION_BASELINE_DISCONNECTED, &wifi)
        == ASTERISKD_SERVICE_ACTION_NONE);
    assert(asteriskd_service_control_on_wifi(&rt, nf_policy_wifi_transition(false, true), &wifi)
        == ASTERISKD_SERVICE_ACTION_STOP && !rt.desired_running);
    assert(asteriskd_service_control_on_wifi(&rt, nf_policy_wifi_transition(true, true), &wifi)
        == ASTERISKD_SERVICE_ACTION_NONE && !rt.desired_running);
    assert(asteriskd_service_control_on_wifi(&rt, nf_policy_wifi_transition(true, false), NULL)
        == ASTERISKD_SERVICE_ACTION_START && rt.desired_running);
    policy.keyguard.enabled = policy.keyguard.lock_stop = policy.keyguard.unlock_start = true;
    rt.keyguard_event_received = true; rt.keyguard_locked = false;
    assert(asteriskd_service_control_on_keyguard(&rt, false, false) == ASTERISKD_SERVICE_ACTION_NONE);
    assert(asteriskd_service_control_on_keyguard(&rt, true, false) == ASTERISKD_SERVICE_ACTION_STOP);
    assert(asteriskd_service_control_on_keyguard(&rt, true, false) == ASTERISKD_SERVICE_ACTION_NONE);
    assert(asteriskd_service_control_on_keyguard(&rt, false, false) == ASTERISKD_SERVICE_ACTION_START);
    policy.schedule.enabled = true;
    assert(asteriskd_cron_parse("0 0 * * *", &policy.schedule.start) == 0);
    assert(asteriskd_cron_parse("* * * * *", &policy.schedule.stop) == 0);
    rt.last_evaluated_time = 1700000000;
    assert(asteriskd_service_control_reconcile_time(&rt, 1700000060) == ASTERISKD_SERVICE_ACTION_STOP);
    assert(!rt.desired_running);
    assert(asteriskd_service_control_reconcile_time(&rt, 1700000060) == ASTERISKD_SERVICE_ACTION_NONE);
}
#endif

static void expect(const char *actual, const char *expected) {
    assert((actual == NULL && expected == NULL) ||
        (actual != NULL && expected != NULL && strcmp(actual, expected) == 0));
}

int main(void) {
    const char *running = "nf-handoff:running", *waiting = "nf-handoff:waiting";
    /* desired, authorized, active, queued start, resume, pause, auto stop,
     * terminal stop, fatal */
    for (int phase = ASTERISKD_PHASE_VALIDATING; phase <= ASTERISKD_PHASE_RUNNING; ++phase) {
        expect(nf_handoff_decision(phase, 1,1,1,0,0,0,0,0,0), running);
        expect(nf_handoff_decision(phase, 0,1,1,0,0,1,0,0,0), waiting);
        expect(nf_handoff_decision(phase, 1,0,1,0,0,0,0,0,0), NULL);
        expect(nf_handoff_decision(phase, 1,1,1,0,0,0,0,0,1), NULL);
        expect(nf_handoff_decision(phase, 0,1,1,0,0,1,0,0,1), NULL);
    }
    /* Helper-managed pause/resume (including a resume behind a pause). */
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 0,1,1,0,0,1,0,0,0), waiting);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 1,1,1,0,1,0,0,0,0), running);
    expect(nf_handoff_decision(ASTERISKD_PHASE_PAUSED, 1,1,1,0,1,1,0,0,0), running);
    expect(nf_handoff_decision(ASTERISKD_PHASE_PAUSED, 1,1,1,0,0,0,0,0,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_PAUSED, 0,1,1,0,0,0,0,0,0), waiting);
    /* TUN full-cycle shutdown and a subsequent accepted automatic START. */
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 0,1,1,0,0,0,1,1,0), waiting);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 1,1,1,1,0,0,1,1,0), running);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPED, 1,1,0,1,0,0,0,0,0), running);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPED, 0,1,0,0,0,0,0,0,0), waiting);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 1,1,1,1,0,0,0,1,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 1,1,1,1,0,0,1,1,1), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPING, 1,1,1,0,0,0,1,1,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPED, 1,1,0,0,0,0,0,0,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_FAILED, 0,1,0,0,0,0,0,0,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_RUNNING, 0,0,1,0,0,0,0,0,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_COUNT, 0,1,1,0,0,0,0,0,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_RUNNING, 1,1,1,0,0,1,0,0,0), NULL);
    /* Fatal or unauthorized reactors never grant handoff, regardless of
     * a queued START or an already accepted policy STOP. */
    for (int phase = ASTERISKD_PHASE_VALIDATING; phase < ASTERISKD_PHASE_COUNT; ++phase) {
        for (int desired = 0; desired <= 1; ++desired) {
            expect(nf_handoff_decision(phase, desired,0,1,1,1,1,1,1,0), NULL);
            expect(nf_handoff_decision(phase, desired,1,1,1,1,1,1,1,1), NULL);
        }
    }
    /* A resident stopped cycle with no authorized queued START must not
     * turn the former desired-running state into an ordinary fresh start. */
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPED, 1,1,0,0,0,0,1,1,0), NULL);
    expect(nf_handoff_decision(ASTERISKD_PHASE_STOPPED, 0,1,0,0,0,0,1,1,0), waiting);
    snapshot_tests();
#ifdef NF_REAL_ASTERISKD
    policy_replay_tests();
#endif
    puts("root service handoff decision and snapshot: OK");
    return 0;
}

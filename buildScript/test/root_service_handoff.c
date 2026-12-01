#include <assert.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>

/* Only the symbolic phase values are needed by the extracted pure function. */
enum asteriskd_phase {
    ASTERISKD_PHASE_VALIDATING, ASTERISKD_PHASE_ACQUIRING,
    ASTERISKD_PHASE_STARTING, ASTERISKD_PHASE_APPLYING_RULES,
    ASTERISKD_PHASE_RUNNING, ASTERISKD_PHASE_STOPPING,
    ASTERISKD_PHASE_STOPPED, ASTERISKD_PHASE_FAILED,
    ASTERISKD_PHASE_PAUSED, ASTERISKD_PHASE_COUNT
};
#include "decision.h"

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
    puts("root service handoff decision: OK");
    return 0;
}

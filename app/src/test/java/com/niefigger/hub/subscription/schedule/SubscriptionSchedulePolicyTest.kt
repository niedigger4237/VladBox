package com.niefigger.hub.subscription.schedule

import org.junit.Assert.*
import org.junit.Test
import com.niefigger.hub.subscription.schedule.SubscriptionSchedulePolicy.Entry
import com.niefigger.hub.subscription.schedule.SubscriptionSchedulePolicy.Schedule

class SubscriptionSchedulePolicyTest {
    @Test fun firstUpdateAndOverdueRunWithoutInitialDelay() {
        assertEquals(Schedule(60, 0), SubscriptionSchedulePolicy.schedule(listOf(Entry(60, 0)), 5000))
        assertEquals(Schedule(60, 0), SubscriptionSchedulePolicy.schedule(listOf(Entry(60, 1000)), 5000))
        assertTrue(SubscriptionSchedulePolicy.isDue(Entry(60, 1000), 4600))
        assertFalse(SubscriptionSchedulePolicy.isDue(Entry(60, 1000), 4599))
    }

    @Test fun differentGroupsUseTheirOwnIntervals() {
        assertEquals(Schedule(15, 100), SubscriptionSchedulePolicy.schedule(
            listOf(Entry(15, 9500), Entry(60, 6500)), 10000))
        assertNull(SubscriptionSchedulePolicy.schedule(emptyList(), 10000))
    }

    @Test fun malformedIntervalsAndClockRollbackAreBounded() {
        assertEquals(Schedule(15, 900), SubscriptionSchedulePolicy.schedule(listOf(Entry(0, 10001)), 10000))
        assertEquals(Schedule(Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong()*60-1),
            SubscriptionSchedulePolicy.schedule(listOf(Entry(Int.MAX_VALUE, 9999)), 10000))
    }
}

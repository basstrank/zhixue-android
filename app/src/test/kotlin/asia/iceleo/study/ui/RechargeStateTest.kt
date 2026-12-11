package asia.iceleo.study.ui

import java.math.BigDecimal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RechargeStateTest {
    @Test
    fun redemptionNeedsANewEntryAfterAnAttempt() {
        val code = "fixture-code"
        assertTrue(RechargeState().acceptsCode(code))
        assertFalse(RechargeState().acceptsCode("  "))
        assertFalse(RechargeState(redemption = LoadState.Loading).acceptsCode(code))
        assertFalse(RechargeState(redemption = LoadState.Ready(BigDecimal.TEN)).acceptsCode(code))
        assertFalse(RechargeState(redemption = LoadState.Failed("待确认")).acceptsCode(code))
    }
}

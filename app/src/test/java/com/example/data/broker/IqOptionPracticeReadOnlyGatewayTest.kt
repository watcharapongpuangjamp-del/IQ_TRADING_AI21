package com.example.data.broker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IqOptionPracticeReadOnlyGatewayTest {

    @Test
    fun convertsUsdToCents() {
        assertEquals(12345L, IqOptionPracticeReadOnlyGateway.toMinorUnits(123.45, "USD"))
    }

    @Test
    fun convertsZeroDecimalCurrencyWithoutAssumingTwoDigits() {
        assertEquals(123L, IqOptionPracticeReadOnlyGateway.toMinorUnits(123.0, "JPY"))
    }

    @Test
    fun convertsThreeDecimalCurrency() {
        assertEquals(12345L, IqOptionPracticeReadOnlyGateway.toMinorUnits(12.345, "KWD"))
    }

    @Test
    fun rejectsAmountWithExcessPrecision() {
        assertThrows(ArithmeticException::class.java) {
            IqOptionPracticeReadOnlyGateway.toMinorUnits(12.345, "USD")
        }
    }

    @Test
    fun rejectsNegativeOrNonFiniteAmount() {
        assertThrows(IllegalArgumentException::class.java) {
            IqOptionPracticeReadOnlyGateway.toMinorUnits(-1.0, "USD")
        }
        assertThrows(IllegalArgumentException::class.java) {
            IqOptionPracticeReadOnlyGateway.toMinorUnits(Double.NaN, "USD")
        }
    }

    @Test
    fun rejectsUnknownCurrency() {
        assertThrows(IllegalArgumentException::class.java) {
            IqOptionPracticeReadOnlyGateway.toMinorUnits(10.0, "ZZZ")
        }
    }
}

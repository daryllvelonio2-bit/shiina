package com.example.shiina.core.safety.gate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-160: non-¥$ currencies, the withdraw verb, and non-EN/ZH strong verbs classify as irreversible. */
class IrreversibleDetectorImp160Test {

    @Test fun euroCheckoutMatchesByStrongWord() {
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("€49.99 Checkout"))
    }

    @Test fun withdrawVerbsClassifyAsPay() {
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("Withdraw money"))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("Cash out"))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("Payout"))
    }

    @Test fun nonEnglishStrongVerbsClassify() {
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("Pagar ahora"))
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("Comprar"))
        assertEquals(IrrevAction.delete, IrreversibleDetector.matchName("Eliminar"))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("支払う"))
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("주문하기"))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("결제하기"))
    }

    @Test fun ordinaryLabelsStayClear() {
        assertNull(IrreversibleDetector.matchName("Product details"))
        assertNull(IrreversibleDetector.matchName("Weather in London"))
    }

    @Test fun expandedTotalLabelsExist() {
        assertTrue("gesamt" in IrreversibleDetector.TOTAL_LABELS)
    }
}

package com.example.shiina.core.action

import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Test

class ApprovalPolicyTest {
    private val ask = ConfirmationRequest(IrrevAction.other, "10086", "Call 10086", null, "calls")

    @Test fun onlyPaymentAndDeclaredAsksAsk() {
        for (level in ActionRisk.entries) {
            assertEquals("$level", Approval.Allow, ApprovalPolicy.decide(Risk(level)))
            assertEquals("$level payment", Approval.Ask, ApprovalPolicy.decide(Risk(level, payment = true)))
            assertEquals("$level ask", Approval.Ask, ApprovalPolicy.decide(Risk(level, ask = ask)))
        }
    }

    @Test fun everyOriginAndAttendance() {
        for (origin in RunOrigin.entries) for (attendance in Attendance.entries) for (group in listOf(false, true)) for (level in ActionRisk.entries) {
            val run = RunProvenance(origin, attendance, group)
            val owner = !group && origin in setOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Trigger)
            // Not spending, no ask needed: the owner's own tasks (on the phone, private chat, scheduled) all proceed; group chat, computer and subtasks only skip irreversible actions
            val noMoney = if (level == ActionRisk.Irreversible && !owner) Approval.Deny else Approval.Allow
            assertEquals("$run $level", noMoney, ApprovalPolicy.decide(Risk(level), run))
            // Spending: only ask when initiated on the phone with a person present; otherwise do not do it
            val pay = if (origin == RunOrigin.Ui && attendance != Attendance.Unattended) Approval.Ask else Approval.Deny
            assertEquals("$run $level payment", pay, ApprovalPolicy.decide(Risk(level, payment = true), run))
            // Dialing, resetting/clearing: the owner's own tasks always ask (in-channel private chat asks, scheduled asks the bound channel); otherwise do not do it
            val asks = if (owner && !(origin == RunOrigin.Ui && attendance == Attendance.Unattended)) Approval.Ask else Approval.Deny
            assertEquals("$run $level ask", asks, ApprovalPolicy.decide(Risk(level, ask = ask), run))
        }
    }
}

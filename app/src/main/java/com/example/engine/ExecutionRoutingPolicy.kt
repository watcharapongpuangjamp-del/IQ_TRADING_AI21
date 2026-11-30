package com.example.engine

import com.example.model.ExecutionMode

/**
 * Fail-closed routing policy for the standalone app.
 *
 * SIMULATION is always local and must never call the remote broker/backend path.
 * PRACTICE requires an independently verified native broker session.
 * REAL remains disabled.
 */
object ExecutionRoutingPolicy {
    fun canExecuteLocalSimulation(mode: ExecutionMode): Boolean =
        mode == ExecutionMode.SIMULATION

    fun canExecutePractice(mode: ExecutionMode, sessionVerified: Boolean, accountMode: String?): Boolean =
        mode == ExecutionMode.DEMO &&
            sessionVerified &&
            accountMode.equals("PRACTICE", ignoreCase = true)

    fun canExecuteReal(mode: ExecutionMode, liveAuthorized: Boolean): Boolean =
        false
}

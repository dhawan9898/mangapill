package com.mangapill.app.ui.screens

import org.junit.rules.ExternalResource

/**
 * Closes a database once the screen that reads from it is gone. An `@After` runs while the screen is
 * still there, and a query it starts just then fails the test. Goes outside the Compose rule (order 0).
 */
class ClosesAfter(private val close: () -> Unit) : ExternalResource() {
    override fun after() = close()
}

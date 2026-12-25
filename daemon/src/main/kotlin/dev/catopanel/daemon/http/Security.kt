package dev.catopanel.daemon.http

import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.response.header

private val headers = mapOf(
    "Content-Security-Policy" to listOf(
        "default-src 'self'", "img-src 'self' data:", "object-src 'none'",
        "base-uri 'none'", "form-action 'self'", "frame-ancestors 'none'",
    ).joinToString("; "),
    "X-Content-Type-Options" to "nosniff",
    "Referrer-Policy" to "no-referrer",
    "Cross-Origin-Opener-Policy" to "same-origin",
)

private val SecurityHeaders = createApplicationPlugin("SecurityHeaders") {
    onCall { call -> headers.forEach { (name, value) -> call.response.header(name, value) } }
}

fun Application.installSecurityHeaders() {
    install(SecurityHeaders)
}

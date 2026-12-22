package com.mobileaicoder.util

/**
 * Starts a helper thread that can never take the app down: any error inside it (for example "read interrupted by close()"
 * when a process is stopped while its output is being read) is swallowed. Names start with "bg-" so the crash handler knows.
 */
fun daemon(name: String, block: () -> Unit): Thread =
    Thread({ try { block() } catch (_: Throwable) { } }, "bg-$name").apply { isDaemon = true; start() }

package jp.ydog.herdr.kt.transport

object Fixture {
    @JvmStatic
    fun main(args: Array<String>) {
        when (args.single()) {
            "echo" -> echo()
            "exit" -> kotlin.system.exitProcess(EXIT_CODE)
            "delayed-exit" -> Thread.sleep(DELAY_MILLIS)
            "await-write" -> awaitWrite()
            "protocol" -> protocol()
            "fragmented" -> fragmented()
            "shutdown-output" -> shutdownOutput()
            "block" -> block()
            "stuck-write" -> stuckWrite()
            "stderr" -> floodStandardError()
        }
    }

    private fun echo() {
        System.out.write(STARTUP_BYTES)
        System.out.flush()
        repeat(STARTUP_BYTES.size) { System.out.write(System.`in`.read()) }
        System.out.flush()
    }

    private fun protocol() {
        System.err.write("remote-diagnostic\n".encodeToByteArray())
        System.err.flush()
        echo()
    }

    private fun awaitWrite() {
        System.out.write('r'.code)
        System.out.flush()
        if (System.`in`.read() >= 0) {
            System.out.write('x'.code)
            System.out.flush()
        }
    }

    private fun fragmented() {
        System.out.write('A'.code)
        System.out.flush()
        if (System.`in`.read() == 1) {
            System.out.write('B'.code)
            System.out.flush()
        }
    }

    private fun block() {
        System.out.write('r'.code)
        System.out.flush()
        System.`in`.read()
    }

    private fun stuckWrite() {
        Runtime.getRuntime().addShutdownHook(Thread { sleepForever() })
        System.out.write("${ProcessHandle.current().pid()}\n".encodeToByteArray())
        System.out.flush()
        sleepForever()
    }

    private fun floodStandardError() {
        repeat(STDERR_BYTES) { System.err.write('e'.code) }
        System.err.flush()
    }

    private fun shutdownOutput() {
        Runtime.getRuntime().addShutdownHook(
            Thread {
                System.out.write('X'.code)
                System.out.flush()
                sleepForever()
            },
        )
        System.out.write('r'.code)
        System.out.flush()
        System.`in`.read()
    }

    private fun sleepForever() {
        while (true) Thread.sleep(LONG_SLEEP_MILLIS)
    }

    private val STARTUP_BYTES = byteArrayOf(0, 0xff.toByte(), 10)
    private const val EXIT_CODE = 23
    private const val DELAY_MILLIS = 200L
    private const val STDERR_BYTES = 1_000_000
    private const val LONG_SLEEP_MILLIS = 10_000L
}

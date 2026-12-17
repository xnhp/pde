package pde.format

import cn.varsa.pde.resolver.cli.PdeRuntimeMissingException
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    exitProcess(run(args))
}

/** Runs `pde format`; returns the exit code (2 when the pde runtime is missing, 1 when `check` finds changes). */
fun run(args: Array<String>): Int {
    val parseResult = try {
        CliParser(args).parse()
    } catch (e: PdeRuntimeMissingException) {
        System.err.println("[ERROR] ${e.message}")
        return 2
    }
    if (parseResult.showHelp) {
        println(CliParser.usage())
        return 0
    }

    val options = parseResult.options
    if (options.inputFile == null && options.repoDir == null && options.stdinPaths.isEmpty()) {
        return 0
    }
    val formatter = FormatterCache.getOrCreate(options)
    val runner = FormatterRunner(formatter, options)
    val result = runner.run()

    if (options.mode == Mode.CHECK) {
        return if (result.changed) 1 else 0
    }
    return 0
}

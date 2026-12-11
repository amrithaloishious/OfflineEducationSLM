package eval

import answer.AnswerServiceV2
import contracts.AnswerService
import stubs.FakeGenerator
import stubs.FakeRetriever
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Minimal Evaluation CLI (Day 3):
 * Reads a golden JSONL file, runs AnswerService per question, logs run configuration
 * (model, quantisation, pack version, chunk size, commit), and prints events,
 * retrieved chunk IDs, answers, and pass/fail checks.
 */
object EvalCli {
    @JvmStatic
    fun main(args: Array<String>) {
        val opts = parseArgs(args)
        val goldenPath = resolveGoldenPath(opts["golden"])
        var questions = GoldenSet.load(goldenPath)
        val limit = opts["limit"]?.toIntOrNull()
        if (limit != null && limit > 0) {
            questions = questions.take(limit)
        }

        val metadata = EvalMetadata(
            model = opts["model"] ?: "stub-FakeGenerator",
            quantisation = opts["quant"] ?: "none",
            packId = opts["pack"] ?: "math10",
            packVersion = opts["pack-version"] ?: "stub-v0",
            chunkSize = opts["chunk-size"] ?: "stub",
            commit = opts["commit"] ?: detectGitCommit(),
            liteMode = opts["lite"] == "true",
        )

        val service: AnswerService = AnswerServiceV2(
            retriever = FakeRetriever(),
            generator = FakeGenerator(delayMs = 0),
        )
        val report = EvalRunner(service).run(questions, metadata)
        val text = EvalRunner.formatReport(report)
        println(text)

        opts["out"]?.let { outPath ->
            val target = Paths.get(outPath)
            target.parent?.let { Files.createDirectories(it) }
            Files.writeString(target, text)
            println("Saved evaluation report to: $target")
        }
    }

    private fun parseArgs(args: Array<String>): Map<String, String> {
        val map = mutableMapOf<String, String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a.startsWith("--")) {
                val key = a.removePrefix("--")
                if (key == "lite") {
                    map["lite"] = "true"
                    i++
                } else if (i + 1 < args.size && !args[i + 1].startsWith("--")) {
                    map[key] = args[i + 1]
                    i += 2
                } else {
                    map[key] = "true"
                    i++
                }
            } else {
                i++
            }
        }
        return map
    }

    private fun resolveGoldenPath(explicit: String?): Path {
        if (explicit != null) return Paths.get(explicit)
        val candidates = listOf(
            Paths.get("eval", "golden_rag_b_draft.jsonl"),
            Paths.get("..", "eval", "golden_rag_b_draft.jsonl"),
        )
        return candidates.firstOrNull { Files.exists(it) }
            ?: error("Could not find golden JSONL file; pass --golden <path>")
    }

    private fun detectGitCommit(): String = try {
        val proc = ProcessBuilder("git", "rev-parse", "--short", "HEAD")
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        if (proc.waitFor() == 0 && out.isNotBlank()) out else "uncommitted"
    } catch (_: Exception) {
        "uncommitted"
    }
}

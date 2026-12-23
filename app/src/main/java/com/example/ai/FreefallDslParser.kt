package com.example.ai

import com.example.model.AgentAction
import com.example.model.UiTreeSnapshot

/**
 * Parses Freefall-style newline-delimited action commands as they stream in:
 *   open "Settings"
 *   find "Battery"
 *   tap 540 1200
 *   long_press 540 1200
 *   swipe 540 1600 540 500
 *   scroll down
 *   type "hello world"
 *   back
 *   home
 *   wait 500
 *   done "Checked battery usage"
 */
object FreefallDslParser {
    private val QUOTED_ARG = Regex("\"((?:\\\\\"|[^\"])*)\"")

    fun parseLine(rawLine: String): AgentAction? {
        val line = rawLine.trim()
            .removePrefix("- ")
            .removePrefix("* ")
            .trim()
        if (line.isBlank() || line.startsWith("#") || line.startsWith("//") || line.startsWith("```")) {
            return null
        }

        // Also support JSON line if a local model outputs JSON instead of DSL
        if (line.startsWith("{") && line.endsWith("}")) {
            return LocalLlamaClient.parseActionJson(line)
        }

        val tokens = tokenize(line)
        if (tokens.isEmpty()) return null
        val cmd = tokens[0].lowercase()

        return when (cmd) {
            "open", "open_app", "launch" -> {
                val app = tokens.drop(1).joinToString(" ").trim().trim('"')
                if (app.isBlank()) null
                else AgentAction(
                    action = "open_app",
                    appName = app,
                    reason = "Open $app",
                    rawJson = line
                )
            }

            "find", "click_text", "tap_text" -> {
                val query = tokens.drop(1).joinToString(" ").trim().trim('"')
                if (query.isBlank()) null
                else AgentAction(
                    action = "find",
                    targetQuery = query,
                    reason = "Find & tap \"$query\"",
                    rawJson = line
                )
            }

            "find_or_scroll", "scroll_find", "locate" -> {
                val query = tokens.drop(1).joinToString(" ").trim().trim('"')
                if (query.isBlank()) null
                else AgentAction(
                    action = "find_or_scroll",
                    targetQuery = query,
                    reason = "Find or scroll to \"$query\"",
                    rawJson = line
                )
            }

            "tap", "click" -> {
                val x = tokens.getOrNull(1)?.toIntOrNull()
                val y = tokens.getOrNull(2)?.toIntOrNull()
                if (x != null && y != null) {
                    AgentAction(action = "tap", x = x, y = y, reason = "Tap ($x, $y)", rawJson = line)
                } else {
                    val q = tokens.drop(1).joinToString(" ").trim().trim('"')
                    if (q.isBlank()) null
                    else AgentAction(action = "find", targetQuery = q, reason = "Tap \"$q\"", rawJson = line)
                }
            }

            "long_press", "longpress", "hold" -> {
                val x = tokens.getOrNull(1)?.toIntOrNull()
                val y = tokens.getOrNull(2)?.toIntOrNull()
                if (x != null && y != null) {
                    AgentAction(action = "long_press", x = x, y = y, reason = "Long press ($x, $y)", rawJson = line)
                } else null
            }

            "swipe", "drag" -> {
                val x1 = tokens.getOrNull(1)?.toIntOrNull()
                val y1 = tokens.getOrNull(2)?.toIntOrNull()
                val x2 = tokens.getOrNull(3)?.toIntOrNull()
                val y2 = tokens.getOrNull(4)?.toIntOrNull()
                if (x1 != null && y1 != null && x2 != null && y2 != null) {
                    AgentAction(
                        action = "swipe",
                        x = x1,
                        y = y1,
                        endX = x2,
                        endY = y2,
                        reason = "Swipe ($x1,$y1)->($x2,$y2)",
                        rawJson = line
                    )
                } else null
            }

            "scroll" -> {
                val dir = tokens.getOrNull(1)?.lowercase() ?: "down"
                AgentAction(
                    action = "scroll",
                    text = dir,
                    reason = "Scroll $dir",
                    rawJson = line
                )
            }

            "type", "input", "write" -> {
                val match = QUOTED_ARG.find(line)
                val text = match?.groupValues?.get(1)?.replace("\\\"", "\"")
                    ?: tokens.drop(1).joinToString(" ")
                if (text.isBlank()) null
                else AgentAction(
                    action = "type",
                    text = text,
                    reason = "Type \"${text.take(28)}\"",
                    rawJson = line
                )
            }

            "back" -> AgentAction(action = "back", reason = "Press Back", rawJson = line)
            "home" -> AgentAction(action = "home", reason = "Go Home", rawJson = line)
            "enter", "ime_enter", "submit_search" -> AgentAction(
                action = "enter",
                reason = "Press Enter",
                rawJson = line
            )
            "wait", "sleep" -> AgentAction(
                action = "wait",
                x = tokens.getOrNull(1)?.toIntOrNull() ?: 600,
                reason = "Wait",
                rawJson = line
            )
            "milestone_done", "step_done", "subtask_done" -> {
                val msg = tokens.drop(1).joinToString(" ").trim().trim('"').ifBlank { "Milestone completed" }
                AgentAction(action = "milestone_done", reason = msg, rawJson = line)
            }
            "done", "finish" -> {
                val msg = tokens.drop(1).joinToString(" ").trim().trim('"').ifBlank { "Task completed" }
                AgentAction(action = "done", reason = msg, rawJson = line)
            }
            "noop", "skip", "ignore", "not_found" -> {
                val msg = tokens.drop(1).joinToString(" ").trim().trim('"')
                    .ifBlank { "Target not visible on current screen" }
                AgentAction(action = "noop", reason = msg, rawJson = line)
            }
            "stuck", "blocked", "fail" -> {
                val msg = tokens.drop(1).joinToString(" ").trim().trim('"')
                    .ifBlank { "Agent got stuck and could not proceed." }
                AgentAction(action = "stuck", reason = msg, rawJson = line)
            }
            "escalate", "escalate_cloud" -> AgentAction(
                action = "escalate_cloud",
                reason = "Escalate to Cloud",
                rawJson = line
            )
            else -> null
        }
    }

    private fun tokenize(line: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var escaped = false
        for (ch in line) {
            when {
                escaped -> {
                    cur.append(ch)
                    escaped = false
                }
                ch == '\\' -> escaped = true
                ch == '"' -> {
                    inQuotes = !inQuotes
                }
                ch.isWhitespace() && !inQuotes -> {
                    if (cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.clear()
                    }
                }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }
}

/**
 * Freefall-style Code-Level Safety Gate:
 * Detects risky actions (delete, pay, send, transfer, uninstall, rm, format, reset)
 * before execution so the user must confirm.
 */
object SafetyGate {
    private val RISKY_KEYWORDS = listOf(
        "delete", "remove", "uninstall", "erase", "format", "factory reset",
        "pay", "checkout", "purchase", "buy now", "confirm order", "place order",
        "transfer", "send money", "upi",
        "rm -rf", "wipe", "reboot", "shutdown"
    )

    fun evaluateRisk(action: AgentAction, snapshot: UiTreeSnapshot): String? {
        if (action.isRisky) return "Model flagged this step as sensitive."
        val targetText = buildString {
            append(action.text.orEmpty()).append(' ')
            append(action.targetQuery.orEmpty()).append(' ')
            append(action.reason).append(' ')
            if (action.x != null && action.y != null) {
                val nearNode = snapshot.nodes.minByOrNull { n ->
                    kotlin.math.abs(n.centerX - action.x) + kotlin.math.abs(n.centerY - action.y)
                }
                if (nearNode != null &&
                    kotlin.math.abs(nearNode.centerX - action.x) < 120 &&
                    kotlin.math.abs(nearNode.centerY - action.y) < 120
                ) {
                    append(nearNode.bestLabel())
                }
            }
        }.lowercase()

        val matched = RISKY_KEYWORDS.firstOrNull { kw -> kw in targetText }
        if (matched != null) {
            return "Sensitive action detected (\"$matched\"). Confirm before executing."
        }
        if (PrivacyGuard.isSensitiveBankingApp(snapshot.packageName) &&
            action.action in setOf("tap", "find", "find_or_scroll", "type", "enter")
        ) {
            return "Banking/UPI app (${snapshot.packageName}) protected — confirm this action before continuing."
        }
        return null
    }
}

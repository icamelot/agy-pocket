package com.agymobile.app.ui

/**
 * Converts common LaTeX math commands into clean typographic Unicode for fast, jank-free Compose display.
 */
object MathFormatter {
    private val symbols = listOf(
        "\\leftrightarrow" to "↔",
        "\\Leftrightarrow" to "⇔",
        "\\rightarrow" to "→",
        "\\Rightarrow" to "⇒",
        "\\leftarrow" to "←",
        "\\Leftarrow" to "⇐",
        "\\mapsto" to "↦",
        "\\subseteq" to "⊆",
        "\\supseteq" to "⊇",
        "\\subset" to "⊂",
        "\\supset" to "⊃",
        "\\forall" to "∀",
        "\\exists" to "∃",
        "\\infty" to "∞",
        "\\approx" to "≈",
        "\\equiv" to "≡",
        "\\propto" to "∝",
        "\\times" to "×",
        "\\cdot" to "·",
        "\\cdots" to "⋯",
        "\\ldots" to "…",
        "\\dots" to "…",
        "\\nabla" to "∇",
        "\\partial" to "∂",
        "\\prod" to "∏",
        "\\sum" to "∑",
        "\\int" to "∫",
        "\\cup" to "∪",
        "\\cap" to "∩",
        "\\neq" to "≠",
        "\\ne" to "≠",
        "\\leq" to "≤",
        "\\le" to "≤",
        "\\geq" to "≥",
        "\\ge" to "≥",
        "\\pm" to "±",
        "\\mp" to "∓",
        "\\in" to "∈",
        "\\notin" to "∉",
        "\\alpha" to "α",
        "\\beta" to "β",
        "\\gamma" to "γ",
        "\\Gamma" to "Γ",
        "\\delta" to "δ",
        "\\Delta" to "Δ",
        "\\epsilon" to "ε",
        "\\varepsilon" to "ε",
        "\\zeta" to "ζ",
        "\\eta" to "η",
        "\\theta" to "θ",
        "\\Theta" to "Θ",
        "\\lambda" to "λ",
        "\\Lambda" to "Λ",
        "\\mu" to "μ",
        "\\nu" to "ν",
        "\\xi" to "ξ",
        "\\pi" to "π",
        "\\Pi" to "Π",
        "\\rho" to "ρ",
        "\\sigma" to "σ",
        "\\Sigma" to "Σ",
        "\\tau" to "τ",
        "\\phi" to "φ",
        "\\varphi" to "φ",
        "\\Phi" to "Φ",
        "\\chi" to "χ",
        "\\psi" to "ψ",
        "\\Psi" to "Ψ",
        "\\omega" to "ω",
        "\\Omega" to "Ω",
        "\\quad" to "  ",
        "\\," to " ",
        "\\;" to " ",
        "\\!" to "",
        "\\left" to "",
        "\\right" to "",
    )

    private val superscripts = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'T' to 'ᵀ',
    )

    private val subscripts = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ', 'n' to 'ₙ', 'x' to 'ₓ',
    )

    private val fracRegex = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
    private val sqrtRegex = Regex("""\\sqrt\{([^{}]+)\}""")
    private val textRegex = Regex("""\\(?:text|mathrm|mathbf|mathcal|mathbb)\{([^{}]+)\}""")
    private val supGroupRegex = Regex("""\^\{([^{}]+)\}""")
    private val subGroupRegex = Regex("""_\{([^{}]+)\}""")
    private val supSingleRegex = Regex("""\^([0-9niT])""")
    private val subSingleRegex = Regex("""_([0-9ijknx])""")

    fun format(latex: String): String {
        var out = latex.trim()
        repeat(3) {
            out = fracRegex.replace(out) { m -> "(${m.groupValues[1]}) / (${m.groupValues[2]})" }
            out = sqrtRegex.replace(out) { m -> "√(${m.groupValues[1]})" }
            out = textRegex.replace(out) { m -> m.groupValues[1] }
        }
        for ((k, v) in symbols) {
            out = out.replace(k, v)
        }
        out = supGroupRegex.replace(out) { m ->
            val inner = m.groupValues[1]
            if (inner.all { it in superscripts }) inner.map { superscripts[it]!! }.joinToString("")
            else "^($inner)"
        }
        out = subGroupRegex.replace(out) { m ->
            val inner = m.groupValues[1]
            if (inner.all { it in subscripts }) inner.map { subscripts[it]!! }.joinToString("")
            else "_$inner"
        }
        out = supSingleRegex.replace(out) { m -> superscripts[m.groupValues[1][0]]?.toString() ?: m.value }
        out = subSingleRegex.replace(out) { m -> subscripts[m.groupValues[1][0]]?.toString() ?: m.value }
        return out.replace(Regex("\\s{2,}"), " ").trim()
    }
}

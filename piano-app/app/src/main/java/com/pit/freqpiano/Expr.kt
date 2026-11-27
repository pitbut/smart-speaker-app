package com.pit.freqpiano

import kotlin.math.*

/**
 * Небольшой парсер математических выражений для функции частот.
 *
 * Поддерживается: + - * / % ^, скобки, унарный минус, числа (1.5, 2e3),
 * переменные (n, N, f0, k, o и любые, переданные в eval),
 * константы pi, e, функции:
 *   sin cos tan asin acos atan exp ln log log2 log10 sqrt abs floor ceil round sign
 *   pow(a,b) min(a,..) max(a,..) mod(a,b) if(c,a,b) pick(i, a0, a1, ...)
 */
class Expr private constructor(private val root: Node, val source: String) {

    fun eval(vars: Map<String, Double>): Double = root.eval(vars)

    private sealed interface Node {
        fun eval(v: Map<String, Double>): Double
    }

    private class Num(val value: Double) : Node {
        override fun eval(v: Map<String, Double>) = value
    }

    private class Var(val name: String) : Node {
        override fun eval(v: Map<String, Double>) =
            v[name] ?: throw ExprException("Неизвестная переменная: $name")
    }

    private class Bin(val op: Char, val a: Node, val b: Node) : Node {
        override fun eval(v: Map<String, Double>): Double {
            val x = a.eval(v)
            val y = b.eval(v)
            return when (op) {
                '+' -> x + y
                '-' -> x - y
                '*' -> x * y
                '/' -> x / y
                '%' -> x - y * floor(x / y)
                '^' -> x.pow(y)
                else -> throw ExprException("Неизвестный оператор $op")
            }
        }
    }

    private class Neg(val a: Node) : Node {
        override fun eval(v: Map<String, Double>) = -a.eval(v)
    }

    private class Call(val name: String, val args: List<Node>) : Node {
        override fun eval(v: Map<String, Double>): Double {
            fun arg(i: Int) = args[i].eval(v)
            fun need(count: Int) {
                if (args.size != count) throw ExprException("$name() ждёт аргументов: $count")
            }
            return when (name) {
                "sin" -> { need(1); sin(arg(0)) }
                "cos" -> { need(1); cos(arg(0)) }
                "tan" -> { need(1); tan(arg(0)) }
                "asin" -> { need(1); asin(arg(0)) }
                "acos" -> { need(1); acos(arg(0)) }
                "atan" -> { need(1); atan(arg(0)) }
                "exp" -> { need(1); exp(arg(0)) }
                "ln" -> { need(1); ln(arg(0)) }
                "log" -> if (args.size == 2) ln(arg(0)) / ln(arg(1)) else { need(1); log10(arg(0)) }
                "log2" -> { need(1); log2(arg(0)) }
                "log10" -> { need(1); log10(arg(0)) }
                "sqrt" -> { need(1); sqrt(arg(0)) }
                "abs" -> { need(1); abs(arg(0)) }
                "floor" -> { need(1); floor(arg(0)) }
                "ceil" -> { need(1); ceil(arg(0)) }
                "round" -> { need(1); round(arg(0)) }
                "sign" -> { need(1); sign(arg(0)) }
                "pow" -> { need(2); arg(0).pow(arg(1)) }
                "mod" -> { need(2); val x = arg(0); val y = arg(1); x - y * floor(x / y) }
                "min" -> { if (args.isEmpty()) throw ExprException("min() без аргументов"); args.minOf { it.eval(v) } }
                "max" -> { if (args.isEmpty()) throw ExprException("max() без аргументов"); args.maxOf { it.eval(v) } }
                "if" -> { need(3); if (arg(0) > 0) arg(1) else arg(2) }
                "pick" -> {
                    if (args.size < 2) throw ExprException("pick(i, a0, a1, ...)")
                    val count = args.size - 1
                    var i = floor(arg(0)).toInt() % count
                    if (i < 0) i += count
                    args[i + 1].eval(v)
                }
                else -> throw ExprException("Неизвестная функция: $name")
            }
        }
    }

    private class Parser(val s: String) {
        var p = 0

        fun parseAll(): Node {
            val n = expr()
            skipWs()
            if (p < s.length) throw ExprException("Лишний символ '${s[p]}' в позиции ${p + 1}")
            return n
        }

        fun skipWs() {
            while (p < s.length && s[p].isWhitespace()) p++
        }

        fun peek(): Char? {
            skipWs()
            return if (p < s.length) s[p] else null
        }

        fun expr(): Node {
            var left = term()
            while (true) {
                val c = peek()
                if (c == '+' || c == '-') {
                    p++
                    left = Bin(c, left, term())
                } else return left
            }
        }

        fun term(): Node {
            var left = unary()
            while (true) {
                val c = peek()
                if (c == '*' || c == '/' || c == '%') {
                    p++
                    left = Bin(c, left, unary())
                } else if (c != null && (c == '(' || (left is Num && c.isLetter()))) {
                    // неявное умножение: 2n, 2(n+1), (n+1)(n+2), 3pi
                    left = Bin('*', left, power())
                } else return left
            }
        }

        fun unary(): Node {
            val c = peek()
            if (c == '-') { p++; return Neg(unary()) }
            if (c == '+') { p++; return unary() }
            return power()
        }

        fun power(): Node {
            val base = primary()
            if (peek() == '^') {
                p++
                return Bin('^', base, unary()) // правоассоциативно
            }
            return base
        }

        fun primary(): Node {
            val c = peek() ?: throw ExprException("Неожиданный конец выражения")
            if (c == '(') {
                p++
                val n = expr()
                if (peek() != ')') throw ExprException("Не хватает ')'")
                p++
                return n
            }
            if (c.isDigit() || c == '.') return number()
            if (c.isLetter() || c == '_') {
                val start = p
                while (p < s.length && (s[p].isLetterOrDigit() || s[p] == '_')) p++
                val name = s.substring(start, p)
                if (peek() == '(') {
                    p++
                    val args = ArrayList<Node>()
                    if (peek() != ')') {
                        args.add(expr())
                        while (peek() == ',') { p++; args.add(expr()) }
                    }
                    if (peek() != ')') throw ExprException("Не хватает ')' после аргументов $name")
                    p++
                    return Call(name.lowercase(), args)
                }
                return when (name) {
                    "pi", "PI" -> Num(PI)
                    "e" -> Num(E)
                    else -> Var(name)
                }
            }
            throw ExprException("Неожиданный символ '$c' в позиции ${p + 1}")
        }

        fun number(): Node {
            val start = p
            while (p < s.length && (s[p].isDigit() || s[p] == '.')) p++
            if (p < s.length && (s[p] == 'e' || s[p] == 'E')) {
                val save = p
                p++
                if (p < s.length && (s[p] == '+' || s[p] == '-')) p++
                if (p < s.length && s[p].isDigit()) {
                    while (p < s.length && s[p].isDigit()) p++
                } else p = save
            }
            val txt = s.substring(start, p).replace(',', '.')
            return Num(txt.toDoubleOrNull() ?: throw ExprException("Плохое число: $txt"))
        }
    }

    companion object {
        fun parse(src: String): Expr {
            val cleaned = src.replace('×', '*').replace('·', '*').replace('−', '-')
            if (cleaned.isBlank()) throw ExprException("Пустая функция")
            return Expr(Parser(cleaned).parseAll(), src)
        }
    }
}

class ExprException(msg: String) : Exception(msg)

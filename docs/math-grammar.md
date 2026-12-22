# Deterministic Math Engine Grammar (`com.education.offlineslm.math`)

This document defines the **strict** grammar accepted by `MathEngine.parse(text)` and `MathEngine.solveText(text)`.
Anything outside this grammar returns `Unsupported` — the engine never guesses.
Phase 7 (word-problem SLM setup) MUST emit equations or commands conforming to this grammar.

## 1. Normalization (before lexing)
- Unicode NFC.
- Any Unicode decimal digit (including Tamil `U+0BE6–U+0BEF`) → ASCII `0–9`.
- Symbols: `× ⋅ · ✕` → `*`, `÷` → `/`, `− – —` → `-`, `²` → `^2`, `³` → `^3`, `√` → `sqrt`.
- Newlines (`\n`, `\r`) → `;` (system-of-equations separator).
- Mixed numbers: `2 1/2` → `(2+1/2)`.
- Thousands separators (`1,000`, `1,00,000`) removed when fewer than two `=` signs exist and the query is not a comma-separated list (AP, HCF/LCM, etc.).
- Trailing `?`, `!`, `.`, and a single trailing `=` (e.g. `5+3=?`) are stripped.
- Trailing `"and verify ..."` clause on polynomial root commands is stripped so the engine verifies internally.
- Harmless outer lead-ins stripped for non-polynomial commands:
  `what is`, `what's`, `calculate`, `compute`, `evaluate`, `work out`, `find (the value of)`, `solve (for x:)`, `please`, `can you`, `could you`.
- Implicit multiplication inserted automatically:
  - `3x` → `3*x`, `2(x+1)` → `2*(x+1)`, `(x+1)(x-1)` → `(x+1)*(x-1)`, `x(x+1)` → `x*(x+1)`, `(x+1)2` → `(x+1)*2`, `2sqrt(4)` → `2*sqrt(4)`.
  - Adjacent numbers (`2 3`) are **rejected** (never silently multiplied).

## 2. Single Public Entry Point
```kotlin
MathEngine.parse(text: String): MathParseResult
MathEngine.solve(task: Task, setupLine: String? = null): MathEngineResult
MathEngine.solveText(text: String, setupLine: String? = null): MathEngineResult
```
All resource limits (`maxDigits`, `maxSteps`, `maxExponent`, `maxTableRows`, `maxPrimeFactorTrial`, `decimalPlaces`, `approxTolerance`, `timeoutMs`) live in `PipelineConfig.mathLimits` (`MathLimits`).
Every Tier B approximate result sets `MathEngineResult.Solved.isApproximate = true` (propagated to `AnswerCard.isApproximate` and `DebugTrace.mathIsApproximate`), prints `"approximately"`, rounds to `decimalPlaces`, and is verified by a second independent computation route within `approxTolerance`.

## 3. Tier A — Exact Operations (`isApproximate = false`)

### 3.1 Core Arithmetic, Percentages & Equations
| Task Type | Accepted Forms (EN + TA) | Verification |
|---|---|---|
| `ARITHMETIC` | `12 * (7 + 5)`, `2^10`, `sqrt(196)`, `2 1/2 + 3/4`, `௧௨ + ௩` | Independent Shunting-Yard RPN evaluation |
| `PERCENTAGE` | `15% of 240`, `200 + 10%`, `500 - 20%`, `15%`, `what percent of 80 is 20`, `percent change from 50 to 60` | Independent formula recompute |
| `LINEAR_EQUATION` | `2x + 3 = 7`, `solve for x: 3(x - 1) = 12` | Exact substitution into original `LHS` and `RHS` |
| `LINEAR_SYSTEM` | `x + 2y = 12, 4x + 3y = 8`, `x + y = 5; x - y = 1` | Exact substitution into both original equations |
| `POLYNOMIAL_FACTOR` | `factorise x^2 - 5x + 6`, `factorize 2x^2 + 7x + 3` | Expand factors & compare coefficients |
| `POLYNOMIAL_ROOTS` | `zeroes of 2x² - 7x + 3`, `zero of p(x) = 3x - 12`, `x^2 - 2 = 0`, `x^3 - 6x^2 + 11x - 6 = 0` | `P(r)=0` substitution; symbolic Vieta for surds; discriminant recompute for no real roots |

### 3.2 Number Theory (EN + TA)
| Task Type | Accepted Forms (EN + TA) | Verification |
|---|---|---|
| `PRIME_FACTORIZE` | `express 180 as a product of its prime factors`, `prime factorisation of 84`, `பகாக் காரணிப்படுத்துக 84`, `பகா காரணிகள் 140` | Multiply factors back to `n` + independent Miller-Rabin primality check on each factor |
| `PRIME_CHECK` | `is 29 prime`, `check whether 91 is a prime number` | Independent Miller-Rabin check + witness divisor check if composite |
| `GCD_HCF` | `HCF of 12 and 18`, `GCD(12, 18, 24)`, `12 மற்றும் 18 இன் மீப்பெரு பொதுக் காரணி`, `12, 18 மீ.பொ.கா` | Divides all inputs + coprime quotient check + prime-factorization GCD |
| `LCM` | `LCM of 12 and 18`, `LCM(4, 6, 8)`, `12 மற்றும் 18 இன் மீச்சிறு பொது மடங்கு`, `12, 18 மீ.சி.ம` | Multiples of all inputs + `gcd × lcm = a × b` (2 numbers) + prime-factorization LCM |
| `GCD_AND_LCM` | `find the HCF and LCM of 39 and 65 [and verify ...]`, `LCM and HCF of 12, 15 and 21` | Full divisibility + `hcf × lcm = product` (2 args) + prime-factor comparison |
| `LCM_FROM_HCF` | `given that HCF(408, 1032) = 24, find LCM(408, 1032)` | Cross-check `a * b == givenGcd * lcm` + Euclid GCD check |
| `EUCLIDEAN_DIVISION` | `divide 17 by 5`, `quotient and remainder of 17 / 5` | Check `a = b·q + r` and `0 ≤ r < |b|` |
| `DIVISIBILITY_CHECK` | `is 84 divisible by 7` | Recompute `a mod b == 0` via quotient multiplication |

### 3.3 Polynomials & Vieta
| Task Type | Accepted Forms | Verification |
|---|---|---|
| `POLYNOMIAL_EVAL` | `evaluate p(x) = x^2 - 3x + 2 at x = 4` | Horner's method vs direct power evaluation |
| `POLYNOMIAL_BINARY` | `(x^2 + 1) + (2x - 3)`, `add/subtract/multiply/divide (p) and (q)` | Multi-point identity check + `A = B·Q + R` for division |
| `POLYNOMIAL_SIMPLIFY` | `simplify (x+1)^2 - x^2` | Multi-point numerical identity check |
| `POLYNOMIAL_VIETA` | `if α and β are zeroes of 2x² - 7x + 3, find α + β and αβ`, `find α² + β²`, `for the cubic polynomial 2x³ - 6x² + 4x - 8, find α + β + γ and αβγ` | Recompute Vieta identities from coefficients and `(α+β)² - 2αβ` |
| `POLY_CONSTRUCT_ROOTS` | `find a quadratic polynomial whose zeroes are 3 and -5` | Substitute every root into constructed `p(x)` and check `p(r) == 0` |
| `POLY_CONSTRUCT_SUM_PROD` | `find a quadratic polynomial whose sum and product of zeroes are 1/5 and -2 respectively` | Check `-b/a == sum` and `c/a == product` |

### 3.4 Arithmetic Progressions (AP)
| Task Type | Accepted Forms | Verification |
|---|---|---|
| `AP_VALIDATE` | `is 2, 5, 8, 11 an AP` | Compare all consecutive differences |
| `AP_COMMON_DIFF` | `common difference of the AP: 9, 4, -1, -6, ...`, `find the first term a and common difference d of the AP: ...` | Check consecutive pairs match |
| `AP_FIRST_TERMS` | `write the first four terms of the AP when a = 12 and d = 7` | Check `t[i] - t[i-1] == d` |
| `AP_NTH_TERM` | `find the 25th term of the AP: 7, 13, 19, 25, ...`, `given a = 7, d = 3, n = 8, find a_n` | Iterative stepping vs closed-form `a + (n-1)d` |
| `AP_TERM_POSITION` | `which term of the AP: 4, 9, 14, 19, ... is 109`, `given a = -18.9, d = 2.5, a_n = 3.6, find n` | Plug `n` back into `a + (n-1)d` |
| `AP_CHECK_MEMBER` | `check whether -120 is a term of the AP: 15, 11, 7, 3, ...` | Recompute `a + (n-1)d` and integrality of `(x-a)/d + 1` |
| `AP_SUM` | `find the sum of the first 16 terms of the AP: 5, 11, 17, ...`, `find the sum: 12 + 16 + 20 + ... + 100`, `sum of the first 25 positive integers` | Iterative sum (for bounded `n`) or `n/2·(a + l)` vs `n/2·(2a + (n-1)d)` |

### 3.5 Exact Tables, Powers/Roots, Geometry & Exact Units
| Task Type | Accepted Forms | Verification |
|---|---|---|
| `MULTIPLICATION_TABLE` | `table of 7`, `multiplication table of 12 up to 15` | Verify `entry[k] == base × k` |
| `POWER_ROOT` (exact) | `cube root of 27`, `fourth root of 16`, `8^(1/3)` | Exact `r^k == x` check |
| `GEOMETRY` (exact) | `area/perimeter of rectangle l=5 w=3`, `square s=4`, `triangle b=6 h=4`, `volume/surface area of cube/cuboid` | Independent formula recompute |
| `UNIT_CONVERSION` (exact) | `5 km to m`, `2500 g to kg`, `2 hours to minutes`, `3 L to ml` | Reverse conversion round-trip |

## 4. Tier B — Approximate Operations (`isApproximate = true`)

Results always include `"approximately"`, round to `limits.decimalPlaces`, and pass a second-route check within `limits.approxTolerance`:

| Task Type | Accepted Forms | Second Verification Route |
|---|---|---|
| `POWER_ROOT` (approx) | `cube root of 10`, `sqrt(2)` (standalone word form), `2^(1/3)` | Raise result to `k` and check `|r^k - x| ≤ tol` (scaled) |
| `SIMPLE_INTEREST` | `simple interest on 1000 at 5% for 2 years` | Year-by-year accumulation vs `P·R·T/100` |
| `COMPOUND_GROWTH` | `compound interest on 1000 at 10% for 2 years [compounded half-yearly]` | Iterative period-by-period compounding vs `P(1 + r/n)^(nt)` |
| `GEOMETRY` (π) | `area/circumference of circle r=7`, `cylinder`, `cone`, `sphere` | Machin formula `π` vs IEEE `Math.PI` within `approxTolerance` |
| `UNIT_CONVERSION` (temp) | `100 C to F`, `32 F to C`, `300 K to C` | Inverse formula round-trip within `approxTolerance` |

## 5. Tier C & Explicitly Unsupported (returns `UNSUPPORTED_MATH`)
- Trigonometry (`sin`, `cos`, `tan`, …), logarithms (`log`, `ln`), factorials (`!`) — absent from legacy `ParserCalculator`
- Complex conjugate roots (`Δ < 0` in quadratics reports `"No real roots"` rather than complex numbers)
- Calculus (`d/dx`, `∫`, limits), matrices, eigenvalues, vectors, group theory
- Single equations with 2+ variables (`x + y = 5`) or systems with ≠ 2 equations/variables
- Polynomials of degree ≥ 4, cubics with no rational root, or factorisation of irreducible quadratics over `ℚ`
- Irrational compound expressions (`sqrt(2) + 1`)
- Division by zero, `maxExpressionLength`, `maxExponent`, `maxDigits`, `maxSteps`, `maxTableRows`, `maxPrimeFactorTrial`, or `timeoutMs` violations
- Any result that fails independent verification

## 6. Format Recommendation for Phase 7 Word-Problem Setup
Emit strictly one line (or two separated by `;`):
- Single unknown: `2x + 3 = 11`
- Two unknowns: `x + y = 10; x - y = 2`
- Domain math command: `HCF of 15 and 20`, `12th term of AP: 200, 275, 350, ...`
Pass that exact string as `setupLine` into `MathEngine.solveText(setup, setupLine = setup)` so the template verbaliser prints `My setup: ...` first.

package fixture

object Pricing {
  val threshold: Int = if (sys.props.contains("pricing.low")) 10 else 20
  val label = "pricing"

  def discount(amount: Int): Int =
    if (amount > threshold && amount < 1000) amount / 10
    else 0

  @SuppressWarnings(Array("stryker4s.mutation.StringLiteral"))
  def describe(amount: Int): String = if (amount >= 0) "positive" else "negative"
}

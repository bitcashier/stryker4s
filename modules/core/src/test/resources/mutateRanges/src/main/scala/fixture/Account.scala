package fixture

final class Account(val balance: BigDecimal) {
  require(balance >= 0, "negative balance")

  def canWithdraw(amount: BigDecimal): Boolean = amount <= balance && amount > 0

  def names(xs: List[String]): List[String] = xs.filter(_.nonEmpty).map(_.trim).distinct
}

package com.manacommunity.api.finance.common;

import java.math.BigDecimal;
import java.time.LocalDate;

public interface FinancialTransaction {
    String getTransactionId();
    BigDecimal getAmount();
    String getCurrency();
    String getDescription();
    String getCategory();
    LocalDate getTransactionDate();
    String getPaymentMethod();
    String getReceiptUrl();
    boolean isCommunityTransaction();
    boolean isPersonalTransaction();
    String getSourceModule();
}

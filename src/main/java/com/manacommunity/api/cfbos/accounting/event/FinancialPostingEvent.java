package com.manacommunity.api.cfbos.accounting.event;

import com.manacommunity.api.cfbos.accounting.dto.FinancialPostingCommand;

public record FinancialPostingEvent(FinancialPostingCommand command) {
}

package com.manacommunity.api.cfbos.accounting.engine;

import com.manacommunity.api.cfbos.accounting.event.FinancialPostingEvent;
import com.manacommunity.common.event.DomainEventMessage;
import com.manacommunity.common.outbox.DomainEventOutboxService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class CanonicalLedgerEventListener {

    private final CanonicalLedgerPostingService postingService;

    @Autowired(required = false)
    private DomainEventOutboxService outboxService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onFinancialPosting(FinancialPostingEvent event) {
        if (event == null || event.command() == null) {
            return;
        }
        try {
            postingService.postOrSkipIfUninitialized(event.command());
        } catch (Exception ex) {
            log.error("[CANONICAL-LEDGER] Failed to post event {}:{} community={}: {}",
                    event.command().getSourceDocumentType(),
                    event.command().getSourceDocumentId(),
                    event.command().getCommunityId(),
                    ex.getMessage(), ex);
            if (outboxService != null) {
                try {
                    String aggregateId = event.command().getSourceDocumentType()
                            + ":" + event.command().getSourceDocumentId();
                    outboxService.enqueue(DomainEventMessage.builder()
                            .eventType("LedgerPostingRetryRequested")
                            .communityId(event.command().getCommunityId())
                            .entityType("LEDGER_POSTING")
                            .entityId(aggregateId)
                            .producerService("mana-community-finance")
                            .metadata(Map.of(
                                    "sourceModule", String.valueOf(event.command().getSourceModule()),
                                    "postingType", String.valueOf(event.command().getPostingType()),
                                    "baseAmount", String.valueOf(event.command().getBaseAmount())))
                            .build());
                } catch (Exception outboxEx) {
                    log.error("[CANONICAL-LEDGER] Outbox fallback also failed for {}:{}: {}",
                            event.command().getSourceDocumentType(),
                            event.command().getSourceDocumentId(),
                            outboxEx.getMessage());
                }
            }
        }
    }
}

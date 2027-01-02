package com.manacommunity.api.finance.controller;

import com.manacommunity.api.finance.entity.BbpsBillFetch;
import com.manacommunity.api.finance.repository.BbpsBillFetchRepository;
import com.manacommunity.api.finance.service.PaymentOrderBridge;
import com.manacommunity.api.user.service.LoggedInUserService;
import com.manacommunity.common.user.model.AppUser;
import com.manacommunity.common.user.security.UserPrincipal;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Profile("!prod")
@RestController
@RequestMapping("/api/v1/bbps")
@RequiredArgsConstructor
public class BbpsController {

    private final LoggedInUserService loggedInUserService;
    private final PaymentOrderBridge paymentOrders;
    private final BbpsBillFetchRepository billFetchRepository;

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class BillerDto {
        private String id;
        private String name;
        private String shortName;
        private String category;
        private String icon;
        private String state;
        private String consumerIdLabel;
        private String consumerIdHint;
        private Integer consumerIdLength;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class BillFetchRequest {
        private String billerId;
        private String consumerId;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class FetchedBillDto {
        private String billerId;
        private String billerName;
        private String consumerId;
        private String customerName;
        private String billNumber;
        private String billDate;
        private String dueDate;
        private BigDecimal amount;
        private BigDecimal overdueAmount;
        private Integer units;
        private String periodFrom;
        private String periodTo;
        private String status;
    }

    @Data @NoArgsConstructor @AllArgsConstructor
    public static class BillPayRequest {
        private String billNumber;
        private String billerId;
        private BigDecimal amount;
        private String method;
    }

    @Data @Builder @NoArgsConstructor @AllArgsConstructor
    public static class BillPaymentResponse {
        private String upiIntentUrl;
        private String phonePeUrl;
        private String transactionRef;
        private Long paymentOrderId;
        private BigDecimal amount;
    }

    private static final List<BillerDto> ELECTRICITY_BILLERS = List.of(
        BillerDto.builder().id("BESCOM").name("BESCOM - Bangalore Electricity Supply Company").shortName("BESCOM").category("ELECTRICITY").icon("ELEC").state("Karnataka").consumerIdLabel("RR Number (Consumer Account No.)").consumerIdHint("e.g. 9123456789").consumerIdLength(10).build(),
        BillerDto.builder().id("TSSPDCL").name("TSSPDCL - Telangana Southern Power Distribution").shortName("TSSPDCL").category("ELECTRICITY").icon("ELEC").state("Telangana").consumerIdLabel("Service Number (CA Number)").consumerIdHint("e.g. 0012345678").consumerIdLength(10).build(),
        BillerDto.builder().id("TATA_POWER_MUMBAI").name("Tata Power - Mumbai Distribution").shortName("Tata Power").category("ELECTRICITY").icon("ELEC").state("Maharashtra").consumerIdLabel("Consumer Number").consumerIdHint("e.g. 4001234567").consumerIdLength(10).build(),
        BillerDto.builder().id("ADANI_ELECTRICITY").name("Adani Electricity - Mumbai").shortName("Adani").category("ELECTRICITY").icon("ELEC").state("Maharashtra").consumerIdLabel("Consumer Account Number").consumerIdHint("e.g. 100023456").build(),
        BillerDto.builder().id("MSEDCL").name("MSEDCL - Maharashtra State Electricity").shortName("MSEDCL").category("ELECTRICITY").icon("ELEC").state("Maharashtra").consumerIdLabel("Consumer Number").consumerIdHint("e.g. 020012345678").build(),
        BillerDto.builder().id("TNEB").name("TNEB - Tamil Nadu Electricity Board").shortName("TNEB").category("ELECTRICITY").icon("ELEC").state("Tamil Nadu").consumerIdLabel("Consumer Number (EB No.)").consumerIdHint("e.g. 001234567890").build(),
        BillerDto.builder().id("BSES_RAJDHANI").name("BSES Rajdhani - South & West Delhi").shortName("BSES Rajdhani").category("ELECTRICITY").icon("ELEC").state("Delhi").consumerIdLabel("Consumer Account Number (CA)").consumerIdHint("e.g. 50012345678").build(),
        BillerDto.builder().id("BSES_YAMUNA").name("BSES Yamuna - East & Central Delhi").shortName("BSES Yamuna").category("ELECTRICITY").icon("ELEC").state("Delhi").consumerIdLabel("Consumer Account Number (CA)").consumerIdHint("e.g. 30012345678").build()
    );

    private static final List<BillerDto> GAS_BILLERS = List.of(
        BillerDto.builder().id("MGL").name("MGL - Mahanagar Gas Limited").shortName("MGL").category("GAS").icon("GAS").state("Maharashtra").consumerIdLabel("Business Partner (BP) Number").consumerIdHint("e.g. 200012345").build(),
        BillerDto.builder().id("IGL").name("IGL - Indraprastha Gas Limited").shortName("IGL").category("GAS").icon("GAS").state("Delhi").consumerIdLabel("BP Number").consumerIdHint("e.g. 100009876").build()
    );

    private static final List<BillerDto> WATER_BILLERS = List.of(
        BillerDto.builder().id("BWSSB").name("BWSSB - Bangalore Water Supply").shortName("BWSSB").category("WATER").icon("WATER").state("Karnataka").consumerIdLabel("Consumer ID").consumerIdHint("e.g. 1234567890").consumerIdLength(10).build(),
        BillerDto.builder().id("MCGM_WATER").name("MCGM - Mumbai Water Supply").shortName("MCGM").category("WATER").icon("WATER").state("Maharashtra").consumerIdLabel("Consumer Number").consumerIdHint("e.g. 010123456789").build(),
        BillerDto.builder().id("HMWSSB").name("HMWSSB - Hyderabad Metro Water").shortName("HMWSSB").category("WATER").icon("WATER").state("Telangana").consumerIdLabel("Service Connection No.").consumerIdHint("e.g. HYD2012345").build(),
        BillerDto.builder().id("DJB").name("DJB - Delhi Jal Board").shortName("DJB").category("WATER").icon("WATER").state("Delhi").consumerIdLabel("K Number").consumerIdHint("e.g. K-1234567").build(),
        BillerDto.builder().id("CMWSSB").name("CMWSSB - Chennai Metro Water").shortName("CMWSSB").category("WATER").icon("WATER").state("Tamil Nadu").consumerIdLabel("Consumer ID").consumerIdHint("e.g. 12345678").build()
    );

    private static final List<BillerDto> BROADBAND_BILLERS = List.of(
        BillerDto.builder().id("JIO_FIBER").name("Jio Fiber - Reliance Jio").shortName("Jio Fiber").category("BROADBAND").icon("WIFI").state("All India").consumerIdLabel("Account Number / Mobile").consumerIdHint("e.g. 10-digit Jio number").build(),
        BillerDto.builder().id("AIRTEL_BROADBAND").name("Airtel Xstream Fiber").shortName("Airtel").category("BROADBAND").icon("WIFI").state("All India").consumerIdLabel("Airtel Account Number").consumerIdHint("e.g. 123456789012").build(),
        BillerDto.builder().id("ACT_BROADBAND").name("ACT Fibernet").shortName("ACT").category("BROADBAND").icon("WIFI").state("Multi").consumerIdLabel("Subscriber ID").consumerIdHint("e.g. ACT12345678").build(),
        BillerDto.builder().id("BSNL_BROADBAND").name("BSNL Bharat Fiber / FTTH").shortName("BSNL").category("BROADBAND").icon("WIFI").state("All India").consumerIdLabel("CA Number / Landline Number").consumerIdHint("e.g. 01112345678").build()
    );

    private static final List<BillerDto> DTH_BILLERS = List.of(
        BillerDto.builder().id("TATA_PLAY").name("Tata Play (formerly Tata Sky)").shortName("Tata Play").category("DTH").icon("TV").state("All India").consumerIdLabel("Subscriber ID (RM ID)").consumerIdHint("e.g. 1234567890").consumerIdLength(10).build(),
        BillerDto.builder().id("DISH_TV").name("Dish TV").shortName("Dish TV").category("DTH").icon("TV").state("All India").consumerIdLabel("VC Number").consumerIdHint("e.g. 01234567890").consumerIdLength(11).build(),
        BillerDto.builder().id("AIRTEL_DTH").name("Airtel Digital TV").shortName("Airtel DTH").category("DTH").icon("TV").state("All India").consumerIdLabel("Customer ID").consumerIdHint("e.g. 3012345678").consumerIdLength(10).build(),
        BillerDto.builder().id("SUN_DIRECT").name("Sun Direct DTH").shortName("Sun Direct").category("DTH").icon("TV").state("South").consumerIdLabel("Smart Card Number").consumerIdHint("e.g. 1234567890123").consumerIdLength(13).build(),
        BillerDto.builder().id("D2H").name("D2H (Videocon D2H)").shortName("D2H").category("DTH").icon("TV").state("All India").consumerIdLabel("Customer ID").consumerIdHint("e.g. 123456789").build()
    );

    private static final List<BillerDto> FASTAG_BILLERS = List.of(
        BillerDto.builder().id("NHAI_ONE").name("NHAI - National Highways Authority (One FASTag)").shortName("NHAI").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. KA01AB1234").build(),
        BillerDto.builder().id("HDFC_FASTAG").name("HDFC Bank FASTag").shortName("HDFC FASTag").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. MH02CD5678").build(),
        BillerDto.builder().id("SBI_FASTAG").name("SBI FASTag - State Bank of India").shortName("SBI FASTag").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. DL03EF9012").build(),
        BillerDto.builder().id("ICICI_FASTAG").name("ICICI Bank FASTag").shortName("ICICI FASTag").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. TN04GH3456").build(),
        BillerDto.builder().id("PAYTM_FASTAG").name("Paytm Payments Bank FASTag").shortName("Paytm FASTag").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. KA05IJ7890").build(),
        BillerDto.builder().id("AXIS_FASTAG").name("Axis Bank FASTag").shortName("Axis FASTag").category("FASTAG").icon("CAR").state("All India").consumerIdLabel("Vehicle Registration Number").consumerIdHint("e.g. GJ06KL2345").build()
    );

    private static final List<BillerDto> MUNICIPAL_TAX_BILLERS = List.of(
        BillerDto.builder().id("GHMC").name("GHMC - Greater Hyderabad Municipal Corporation").shortName("GHMC").category("MUNICIPAL_TAX").icon("GOV").state("Telangana").consumerIdLabel("PTIN (Property Tax ID No.)").consumerIdHint("e.g. 123456789").build(),
        BillerDto.builder().id("BBMP").name("BBMP - Bruhat Bengaluru Mahanagara Palike").shortName("BBMP").category("MUNICIPAL_TAX").icon("GOV").state("Karnataka").consumerIdLabel("PID Number / Application ID").consumerIdHint("e.g. 1234567890").build(),
        BillerDto.builder().id("BMC").name("BMC - Brihanmumbai Municipal Corporation").shortName("BMC").category("MUNICIPAL_TAX").icon("GOV").state("Maharashtra").consumerIdLabel("Property Account Number").consumerIdHint("e.g. 0123456789").build(),
        BillerDto.builder().id("MCD").name("MCD - Municipal Corporation of Delhi").shortName("MCD").category("MUNICIPAL_TAX").icon("GOV").state("Delhi").consumerIdLabel("Property ID / UPIC No.").consumerIdHint("e.g. D0123456").build(),
        BillerDto.builder().id("PCMC").name("PCMC - Pimpri-Chinchwad Municipal Corporation").shortName("PCMC").category("MUNICIPAL_TAX").icon("GOV").state("Maharashtra").consumerIdLabel("Property Number").consumerIdHint("e.g. PCM/1234/567").build(),
        BillerDto.builder().id("NMMC").name("NMMC - Navi Mumbai Municipal Corporation").shortName("NMMC").category("MUNICIPAL_TAX").icon("GOV").state("Maharashtra").consumerIdLabel("Assessment Number").consumerIdHint("e.g. 12345678").build(),
        BillerDto.builder().id("CMC_CHENNAI").name("Greater Chennai Corporation").shortName("Chennai Corp").category("MUNICIPAL_TAX").icon("GOV").state("Tamil Nadu").consumerIdLabel("Zone-Division-Bill No.").consumerIdHint("e.g. 1-2-12345678").build()
    );

    private static final List<BillerDto> CREDIT_CARD_BILLERS = List.of(
        BillerDto.builder().id("HDFC_CC").name("HDFC Bank Credit Card").shortName("HDFC").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 4111 1111 1111 1111").consumerIdLength(16).build(),
        BillerDto.builder().id("SBI_CC").name("SBI Card - State Bank Credit").shortName("SBI Card").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 5425 2334 3010 9903").consumerIdLength(16).build(),
        BillerDto.builder().id("ICICI_CC").name("ICICI Bank Credit Card").shortName("ICICI").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 4000 0566 5566 5556").consumerIdLength(16).build(),
        BillerDto.builder().id("AXIS_CC").name("Axis Bank Credit Card").shortName("Axis").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 5425 2334 3010 9903").consumerIdLength(16).build(),
        BillerDto.builder().id("KOTAK_CC").name("Kotak Mahindra Bank Credit Card").shortName("Kotak").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 4111 1111 1111 1111").consumerIdLength(16).build(),
        BillerDto.builder().id("AMEX_CC").name("American Express India").shortName("Amex").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Card Number (15 digits)").consumerIdHint("e.g. 3714 496353 98431").consumerIdLength(15).build(),
        BillerDto.builder().id("INDUSIND_CC").name("IndusInd Bank Credit Card").shortName("IndusInd").category("CREDIT_CARD").icon("CARD").state("All India").consumerIdLabel("Credit Card Number (16 digits)").consumerIdHint("e.g. 4111 1111 1111 1111").consumerIdLength(16).build()
    );

    private static final List<BillerDto> EDUCATION_BILLERS = List.of(
        BillerDto.builder().id("CBSE").name("CBSE - Central Board of Secondary Education").shortName("CBSE").category("EDUCATION").icon("EDU").state("All India").consumerIdLabel("Application / Roll Number").consumerIdHint("e.g. 3012345678").build(),
        BillerDto.builder().id("DU").name("Delhi University Fee Portal").shortName("DU").category("EDUCATION").icon("EDU").state("Delhi").consumerIdLabel("Enrollment Number").consumerIdHint("e.g. DU2024001234").build(),
        BillerDto.builder().id("BITS").name("BITS Pilani - Fee Payment").shortName("BITS Pilani").category("EDUCATION").icon("EDU").state("Rajasthan").consumerIdLabel("Student ID (BITS ID)").consumerIdHint("e.g. 2024A7PS1234G").build(),
        BillerDto.builder().id("AMITY").name("Amity University Fee Portal").shortName("Amity").category("EDUCATION").icon("EDU").state("Multi").consumerIdLabel("Enrollment Number").consumerIdHint("e.g. A2024123456").build(),
        BillerDto.builder().id("VTU").name("VTU - Visvesvaraya Technological University").shortName("VTU").category("EDUCATION").icon("EDU").state("Karnataka").consumerIdLabel("USN (University Seat Number)").consumerIdHint("e.g. 1RV21CS001").build(),
        BillerDto.builder().id("SCHOOL_GENERIC").name("School Fee Payment (Generic)").shortName("School Fee").category("EDUCATION").icon("EDU").state("All India").consumerIdLabel("Admission / Roll Number").consumerIdHint("e.g. 2024-12345").build()
    );

    private static final List<BillerDto> LPG_BILLERS = List.of(
        BillerDto.builder().id("HP_GAS").name("HP Gas - Hindustan Petroleum LPG").shortName("HP Gas").category("LPG").icon("GAS").state("All India").consumerIdLabel("LPG Consumer ID").consumerIdHint("e.g. HP123456789").build(),
        BillerDto.builder().id("BHARAT_GAS").name("Bharat Gas - BPCL LPG").shortName("Bharat Gas").category("LPG").icon("GAS").state("All India").consumerIdLabel("LPG Consumer ID").consumerIdHint("e.g. BG987654321").build(),
        BillerDto.builder().id("INDANE_GAS").name("Indane Gas - IOCL LPG").shortName("Indane Gas").category("LPG").icon("GAS").state("All India").consumerIdLabel("LPG Consumer ID").consumerIdHint("e.g. IG456789012").build()
    );

    private static final List<BillerDto> LANDLINE_BILLERS = List.of(
        BillerDto.builder().id("BSNL_LANDLINE").name("BSNL Landline / PSTN").shortName("BSNL").category("LANDLINE").icon("PHONE").state("All India").consumerIdLabel("Telephone Number").consumerIdHint("e.g. 01123456789").build(),
        BillerDto.builder().id("MTNL_DELHI").name("MTNL Delhi - Landline").shortName("MTNL Delhi").category("LANDLINE").icon("PHONE").state("Delhi").consumerIdLabel("Telephone / Account Number").consumerIdHint("e.g. 01123456789").build(),
        BillerDto.builder().id("MTNL_MUMBAI").name("MTNL Mumbai - Landline").shortName("MTNL Mumbai").category("LANDLINE").icon("PHONE").state("Maharashtra").consumerIdLabel("Telephone / Account Number").consumerIdHint("e.g. 02223456789").build(),
        BillerDto.builder().id("AIRTEL_LANDLINE").name("Airtel Landline / Broadband").shortName("Airtel").category("LANDLINE").icon("PHONE").state("All India").consumerIdLabel("Airtel Account Number").consumerIdHint("e.g. 123456789012").build(),
        BillerDto.builder().id("ACT_LANDLINE").name("ACT Fibernet - Voice").shortName("ACT").category("LANDLINE").icon("PHONE").state("Multi").consumerIdLabel("Subscriber ID").consumerIdHint("e.g. ACT12345678").build()
    );

    private static final Map<String, List<BillerDto>> BILLER_CATALOGUE = Map.ofEntries(
        Map.entry("ELECTRICITY",   ELECTRICITY_BILLERS),
        Map.entry("GAS",           GAS_BILLERS),
        Map.entry("WATER",         WATER_BILLERS),
        Map.entry("BROADBAND",     BROADBAND_BILLERS),
        Map.entry("DTH",           DTH_BILLERS),
        Map.entry("FASTAG",        FASTAG_BILLERS),
        Map.entry("MUNICIPAL_TAX", MUNICIPAL_TAX_BILLERS),
        Map.entry("CREDIT_CARD",   CREDIT_CARD_BILLERS),
        Map.entry("EDUCATION",     EDUCATION_BILLERS),
        Map.entry("LPG",           LPG_BILLERS),
        Map.entry("LANDLINE",      LANDLINE_BILLERS)
    );

    @GetMapping("/billers")
    public ResponseEntity<List<BillerDto>> getBillers(@RequestParam(defaultValue = "ELECTRICITY") String category) {
        log.info("[BBPS] getBillers category={}", category);
        return ResponseEntity.ok(BILLER_CATALOGUE.getOrDefault(category.toUpperCase(), List.of()));
    }

    @PostMapping("/bill/fetch")
    public ResponseEntity<FetchedBillDto> fetchBillAndTrack(
            @RequestBody BillFetchRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        log.info("[BBPS] fetchBill billerId={} consumerId={}", request.getBillerId(), request.getConsumerId());
        BillerDto biller = BILLER_CATALOGUE.values().stream().flatMap(List::stream)
                .filter(b -> b.getId().equals(request.getBillerId())).findFirst().orElse(null);
        String billerName = biller != null ? biller.getName() : request.getBillerId();

        LocalDate now = LocalDate.now();
        LocalDate periodFrom = now.withDayOfMonth(1).minusMonths(1);
        LocalDate periodTo = now.withDayOfMonth(1).minusDays(1);
        LocalDate dueDate = now.withDayOfMonth(20);
        if (dueDate.isBefore(now)) dueDate = dueDate.plusMonths(1);

        String category = biller != null ? biller.getCategory() : "ELECTRICITY";
        int units = "ELECTRICITY".equals(category) ? 150 + ThreadLocalRandom.current().nextInt(80) : 0;
        BigDecimal amount = switch (category) {
            case "ELECTRICITY"   -> BigDecimal.valueOf(Math.round(units * 6.50 + 180.0)).setScale(2);
            case "GAS"           -> BigDecimal.valueOf(680 + ThreadLocalRandom.current().nextInt(400)).setScale(2);
            case "WATER"         -> BigDecimal.valueOf(320 + ThreadLocalRandom.current().nextInt(200)).setScale(2);
            case "BROADBAND"     -> BigDecimal.valueOf(699 + ThreadLocalRandom.current().nextInt(400)).setScale(2);
            case "DTH"           -> BigDecimal.valueOf(299 + ThreadLocalRandom.current().nextInt(300)).setScale(2);
            case "FASTAG"        -> BigDecimal.valueOf(200 + ThreadLocalRandom.current().nextInt(300)).setScale(2);
            case "MUNICIPAL_TAX" -> BigDecimal.valueOf(4500 + ThreadLocalRandom.current().nextInt(6000)).setScale(2);
            case "CREDIT_CARD"   -> BigDecimal.valueOf(3200 + ThreadLocalRandom.current().nextInt(12000)).setScale(2);
            case "EDUCATION"     -> BigDecimal.valueOf(15000 + ThreadLocalRandom.current().nextInt(25000)).setScale(2);
            case "LPG"           -> BigDecimal.valueOf(850 + ThreadLocalRandom.current().nextInt(200)).setScale(2);
            case "LANDLINE"      -> BigDecimal.valueOf(320 + ThreadLocalRandom.current().nextInt(300)).setScale(2);
            default              -> BigDecimal.valueOf(999).setScale(2);
        };

        String billNumber = "BBPS-" + request.getBillerId().substring(0, Math.min(4, request.getBillerId().length()))
                + "-" + (System.currentTimeMillis() % 1_000_000L);

        if (principal != null) {
            AppUser user = loggedInUserService.resolve(principal);
            Long communityId = user.getCommunity() != null ? user.getCommunity().getId() : null;
            billFetchRepository.save(BbpsBillFetch.builder()
                    .communityId(communityId).userId(user.getId())
                    .billerId(request.getBillerId()).billerName(billerName)
                    .consumerId(request.getConsumerId()).billNumber(billNumber)
                    .billAmount(amount).dueDate(dueDate).status("FETCHED").build());
        }

        return ResponseEntity.ok(FetchedBillDto.builder()
                .billerId(request.getBillerId()).billerName(billerName)
                .consumerId(request.getConsumerId()).customerName("Resident Account")
                .billNumber(billNumber).billDate(periodFrom.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .dueDate(dueDate.format(DateTimeFormatter.ISO_LOCAL_DATE)).amount(amount)
                .units(units > 0 ? units : null)
                .periodFrom(periodFrom.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .periodTo(periodTo.format(DateTimeFormatter.ISO_LOCAL_DATE)).status("DUE").build());
    }

    @PostMapping("/bill/pay")
    public ResponseEntity<BillPaymentResponse> payBill(
            @RequestBody BillPayRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        log.info("[BBPS] payBill billNumber={} billerId={} amount={} method={}",
                request.getBillNumber(), request.getBillerId(), request.getAmount(), request.getMethod());
        BigDecimal amount = request.getAmount() != null ? request.getAmount() : BigDecimal.ZERO;
        AppUser user = loggedInUserService.resolve(principal);
        Long communityId = user.getCommunity() != null ? user.getCommunity().getId() : null;

        String idempotencyKey = "BBPS-" + request.getBillNumber() + "-" + user.getId();
        PaymentOrderBridge.PaymentOrderRow paymentOrder = paymentOrders.insertOrder(
                communityId, idempotencyKey, "UPI_DIRECT", "BBPS_BILL", 0L, user.getId(),
                amount, null, "INITIATED");

        billFetchRepository.findByBillNumberAndUserIdAndPaymentOrderIdIsNull(request.getBillNumber(), user.getId())
                .ifPresent(f -> {
                    f.setPaymentOrderId(paymentOrder.id());
                    f.setStatus("PAYMENT_INITIATED");
                    billFetchRepository.save(f);
                });

        return ResponseEntity.ok(BillPaymentResponse.builder()
                .upiIntentUrl(null).phonePeUrl(null)
                .transactionRef(paymentOrder.idempotencyKey())
                .paymentOrderId(paymentOrder.id()).amount(amount).build());
    }

    @PostMapping("/payment/callback")
    public ResponseEntity<Map<String, Object>> paymentCallback(
            @RequestBody Map<String, String> body,
            @AuthenticationPrincipal UserPrincipal principal) {
        String idempotencyKey = body.get("transactionRef");
        String upiTxnId = body.getOrDefault("upiTransactionId", "UNKNOWN");
        boolean ownBill = idempotencyKey != null && principal != null
                && paymentOrders.findByIdempotencyKey(idempotencyKey)
                        .filter(o -> "BBPS_BILL".equals(o.referenceType()) && principal.getId().equals(o.payerUserId()))
                        .isPresent();
        if (!ownBill) {
            return ResponseEntity.status(404).body(Map.of("status", "FAILED", "error", "No such bill payment"));
        }
        paymentOrders.markAwaitingConfirmation(idempotencyKey, upiTxnId);
        return ResponseEntity.ok(Map.of("status", "PENDING_CONFIRMATION", "transactionRef", idempotencyKey));
    }
}

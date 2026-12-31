Feature: Finance & CFBOS microservice dashboard and ledger RBAC verification

  Background:
    * url baseUrl

  Scenario: Unauthenticated finance calls fail and resident vs admin dashboards enforce permissions
    * configure headers = null
    Given path '/api/finance/dashboard/resident'
    When method GET
    Then match [400, 401, 403] contains responseStatus

    Given path '/api/finance/dashboard/resident'
    And param flatNumber = 'KT-101'
    And param tower = 'KT'
    And header Authorization = 'Bearer ' + residentToken
    When method GET
    Then match [200, 403] contains responseStatus

    Given path '/api/finance/invoices/period/2026-12'
    And header Authorization = 'Bearer ' + residentToken
    When method GET
    Then status 403

    Given path '/api/finance/invoices/period/2026-12'
    And header Authorization = 'Bearer ' + adminToken
    When method GET
    Then status 200

    Given path '/api/finance/dashboard/admin'
    And header Authorization = 'Bearer ' + adminToken
    When method GET
    Then status 200

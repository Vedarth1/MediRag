# Remaining dependency advisories

Baseline OSV 398 IDs, framework upgrade 48, final compatible patches 4. These four matches are in Spring Framework 6.2.19. The GHSA CVSS rating and vendor Spring severity differ, so both are listed. Static applicability review found no affected features in current application source; an independent assessment and upgrade/enterprise-supported fix remain required. Spring 7.0.9 or an enterprise Spring 6.2.20 build contains the fixes. Boot 4 / Framework 7 is a major stack upgrade requiring separate compatibility planning.

| Advisory | OSV/GHSA severity | Vendor severity | Resolved module | App applicability evidence |
|---|---|---|---|---|
| [GHSA-9qf2-26p9-2q2q](https://osv.dev/vulnerability/GHSA-9qf2-26p9-2q2q) | Critical 9.8 | [Medium](https://spring.io/security/cve-2026-47892/) | org.springframework:spring-webflux 6.2.19 | Requires functional WebFlux endpoints deployed with DispatcherServlet. Gateway runs on Netty, downstream services use annotated MVC controllers. |
| [GHSA-j9f9-w8pj-32f8](https://osv.dev/vulnerability/GHSA-j9f9-w8pj-32f8) | Critical 9.8 | [Low](https://spring.io/security/cve-2026-47890/) | org.springframework:spring-webflux 6.2.19, org.springframework:spring-webmvc 6.2.19 | Requires streaming server-side view fragments as SSE. No SSE or view fragments were found. |
| [GHSA-pc63-qcmh-9cmg](https://osv.dev/vulnerability/GHSA-pc63-qcmh-9cmg) | Critical 9.8 | [Medium](https://spring.io/security/cve-2026-47884/) | org.springframework:spring-webmvc 6.2.19 | Requires XsltView and implicit catch-all view selection. No XSLT view renderer/catch-all rendering was found. |
| [GHSA-549f-4rpc-3rw9](https://osv.dev/vulnerability/GHSA-549f-4rpc-3rw9) | Medium 6.1 | [Medium](https://spring.io/security/cve-2026-59281/) | org.springframework:spring-web 6.2.19 | Requires HTML-escaped Errors and field error rendering. Application validation handlers return JSON and no HTML rendering path was found. |

# Coretax: what it needs and how our requirements fit

28 November 2026. Research notes for the tax review (module FIN-TAX). Nothing here changes a requirement.
Not legal advice: a tax adviser has to confirm the rules before they are built.

Later the same day the tax requirements were reviewed and agreed against these findings (BR-23 and the FIN-TAX
module). The gap table below describes the requirements before that review. Still open: the provider (Q-83). Left
out of the first version: VAT collectors, exports and exemptions, luxury goods tax, self-assessed VAT on services
from abroad, and annual returns.

Confidence:
- **DJP**: read on or reported from a DJP page (pajak.go.id).
- **Secondary**: consultancy, vendor or news sites only. The regulation text was not read.
- **General**: from the model's background knowledge, not checked in this research.

## What Coretax expects

| Topic | Rule | Confidence |
| --- | --- | --- |
| Integration | Bulk import of XML files, with DJP templates and Excel converters (page updated 20 Nov 2026) | DJP |
| Direct connection | Host-to-host goes through a licensed provider (PJAP). No public DJP API was confirmed | Secondary, sources differ |
| XML available | Output tax invoices, input invoice returns, other documents, VAT return attachments, withholding slips (unification and PPh 21/26) | DJP |
| Invoice number | 17 digits, assigned by Coretax when the invoice is uploaded and approved (PER-11/PJ/2025) | Secondary |
| Upload deadline | 20th of the month after the invoice date; a late invoice is not valid | Secondary |
| Corrections | Replacement invoice, or cancellation (wrong buyer identity must be cancelled, not replaced) | Secondary |
| VAT rate | 12% on a base of 11/12 for non-luxury goods and services (PMK 131/2024); full base for luxury goods | DJP |
| Input VAT | Same period by default, may be credited up to three later periods | DJP statement (2025) |
| PPh deadlines | Pay by the 15th, report by the 20th of the following month | DJP |
| PPN deadlines | Pay and report by the end of the following month, paying before reporting | DJP |
| Return corrections | PER-12/PJ/2026, from 1 October 2026: a correction replaces the earlier figures rather than adding the difference | Secondary |
| Withholding (PPh 23) time | Earliest of paid, made available for payment, or due (PP 94/2010 art. 15(3), amended by PP 55/2022) | Secondary |
| Identity | 16-digit NPWP and place of business number (NITKU) on documents | DJP (template page) |
| Advances | VAT is due, and a tax invoice made, when money is received before delivery | General |
| Foreign currency | Tax amounts are in rupiah at the Minister of Finance weekly rate, not the book rate | General |
| VAT collectors | Government bodies and some state companies pay the VAT to the state, not to the seller | General |

## Gaps against our requirements

| Need | Today |
| --- | --- |
| Tax identity: NPWP or other ID with its type, NITKU, country, address, email | Company has a "tax number"; customers and suppliers a "tax identity" (FR-116, FR-56, FR-65) |
| Goods or service code and unit code on each invoice line | Not required (FR-57, draft FR-89) |
| Tax code carries transaction code, base factor, luxury rate, withholding object code | Draft FR-83 has type, rate, dates and account |
| Tax invoice status: to upload, approved with number, replaced, cancelled | Draft FR-84 only records a number |
| Upload deadline warning | None |
| Tax invoice on a customer advance | Advances and unallocated receipts carry no tax |
| Input VAT: choose crediting period, compare with Coretax data, return XML | None |
| Withholding when due, not only when paid | FR-72 calculates it when a payment is prepared |
| Slip number received from customers | FR-60 records the amount withheld only |
| Customers who collect VAT themselves | Not handled |
| Tax exchange rate separate from book rate; rupiah tax for a non-rupiah group | One rate per currency and date (FR-16) |
| Filed return corrected by replacement | Draft FR-88 and Q-44 |

Issued invoices are already immutable (RULE-29) and have their own gapless number (RULE-30). Our number stays
separate from the Coretax number.

PPh 21 stays with the external payroll service (decision in Q-50). Annual returns are not covered here.

## Sources

- https://www.pajak.go.id/id/kenali-coretax/spt-tahunan/template-xml
- https://pajak.go.id/coretaxpedia/batas-waktu-pelaporan-pembayaran
- https://www.pajak.go.id/en/node/113453
- https://www.pajak.go.id/en/node/114133
- https://pajakku.com/artikel/per-11pj2025-pokok-perubahan-faktur-pajak-dalam-coretax
- https://ortax.org/simak-ketentuan-relaksasi-faktur-pajak-dalam-per-11-2025
- https://mrbfinance.com/en/batas-waktu-upload-e-faktur-coretax-sesuai-per-11-pj-2025/
- https://konsulpajak.com/per-12-pj-2026-pembetulan-spt-coretax/
- https://news.ddtc.co.id/kapan-saat-terutang-pph-pasal-23-7648
- https://www.sipajak.com/post/integrasi-faktur-coretax-manual-pjap-host-to-host

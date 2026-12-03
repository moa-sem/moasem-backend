-- 영수증 없이도 지출을 신청할 수 있게 한다(현금·계좌이체처럼 영수증이 없는 지출).
-- 증빙 네 값은 함께 채워지거나 함께 비어 있다(엔티티가 묶어서 다룬다).
alter table spendings alter column evidence_type        drop not null;
alter table spendings alter column evidence_storage_key drop not null;
alter table spendings alter column evidence_mime_type   drop not null;

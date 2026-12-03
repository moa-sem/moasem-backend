-- 온라인 결제(쿠팡·배달앱 등) 표시. 장소가 없는 지출 중 "원래 매장이 없는 결제"와
-- "장소를 안 적은 결제"를 구분한다. 기존 지출은 매장 결제로 본다.
alter table spendings add column online boolean not null default false;

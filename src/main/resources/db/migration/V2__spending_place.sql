-- 지출 동선 지도용. 기존 지출에는 값이 없으므로 모두 nullable이다.
-- 장소 세 값은 함께 채워지거나 함께 비어 있다(엔티티가 묶어서 다룬다).
alter table spendings add column place_name text;
alter table spendings add column latitude   double precision;
alter table spendings add column longitude  double precision;

-- spent_on은 날짜만 있어 같은 날 지출의 순서를 알 수 없다. 영수증에서 읽은 결제 시각을 따로 둔다.
alter table spendings add column spent_time time;

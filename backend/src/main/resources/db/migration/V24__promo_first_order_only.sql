-- A promo code that only works on a customer's first order. "First" is checked by the mobile number on
-- the order (so a guest checking out again with the same number cannot use it twice) and by the account.
alter table promo_codes add column first_order_only boolean not null default false;

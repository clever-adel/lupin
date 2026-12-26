-- One-time campaign. Subsequent changes, including deactivation, belong to Promotions.
with hoodie as (
    select c.id
    from categories c join departments d on d.id = c.department_id
    where d.slug = 'men' and d.status = 'ACTIVE' and c.slug = 'hoodie' and c.active
), campaign as (
    insert into promotions (name_en, name_ar, automatic, type, buy_qty, free_qty, scope, active)
    select '3 Hoodies for the Price of 2', '٣ هوديز بسعر ٢', true, 'BUY_X_GET_Y', 2, 1, 'CATEGORY', true
    from hoodie h
    where not exists (
        select 1 from promotions p join promotion_targets t on t.promotion_id = p.id
        where p.automatic and p.active and p.type = 'BUY_X_GET_Y' and p.scope = 'CATEGORY'
          and p.buy_qty = 2 and p.free_qty = 1 and t.target_id = h.id
          and p.min_order_value = 0 and (p.starts_at is null or p.starts_at <= now())
          and (p.ends_at is null or p.ends_at > now())
    )
    returning id
), targeted as (
    insert into promotion_targets (promotion_id, target_id)
    select campaign.id, hoodie.id from campaign cross join hoodie
    returning promotion_id, target_id
)
insert into audit_logs (action, entity_type, entity_id, detail)
select 'PROMOTION_CREATE', 'promotion', promotion_id::text,
       jsonb_build_object('source', 'Flyway V26', 'categoryId', target_id, 'buyQty', 2, 'freeQty', 1)
from targeted;

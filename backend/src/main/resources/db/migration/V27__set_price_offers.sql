-- A set of pieces at one price: "value" is what the whole set costs.
alter table promotions
    drop constraint promotions_type_check,
    add constraint promotions_type_check
        check (type in ('PERCENT','FIXED','FREE_DELIVERY','BUY_X_GET_Y','SET_PRICE')),
    add constraint promotion_set_price check (type <> 'SET_PRICE' or (value > 0 and scope = 'ALL' and automatic));

-- What fills each place in a set. The rows of one position are the customer's choices for that place: any
-- product of a category (and the categories under it), or one of the listed products. Like promotion_targets
-- there is no foreign key: a place whose products are all gone stays, empty, so the set stops instead of
-- being sold for the same price with a piece missing.
create table promotion_set_pieces (
    promotion_id bigint not null references promotions (id) on delete cascade,
    position     smallint not null check (position between 1 and 6),
    category_id  int,
    product_id   bigint,
    check (num_nonnulls(category_id, product_id) = 1),
    unique (promotion_id, position, product_id)
);

-- The products that can fill each place. An empty place has a single row without a product.
create view promotion_set_products as
with recursive tree (promotion_id, position, category_id) as (
    select promotion_id, position, category_id from promotion_set_pieces where category_id is not null
    union
    select t.promotion_id, t.position, c.id from categories c join tree t on c.parent_id = t.category_id
)
select s.promotion_id, s.position, p.id as product_id
from promotion_set_pieces s left join products p on p.id = s.product_id and p.deleted_at is null
where s.product_id is not null
union
select t.promotion_id, t.position, p.id
from tree t left join products p on p.category_id = t.category_id and p.deleted_at is null;

-- The owner's three sets (2026-12-29), with any hoodie the customer likes. Saved switched off: "Run 48 hours
-- now" on the Offers page starts each one. A set is saved only where everything in it exists.
do $$
declare
    offer record;
    hoodies int;
    others bigint[];
    new_id bigint;
begin
    select c.id into hoodies from categories c join departments d on d.id = c.department_id
    where d.slug = 'men' and c.slug = 'hoodie';
    if hoodies is null then
        return;
    end if;
    for offer in
        select * from (values
            ('Any 2 hoodies + crewneck: 999 EGP', 'أي 2 هودي + كرو نك بـ 999 جنيه', 999, 2,
             array['the-safehouse-h-m-taupe-brown-crew-neck-sweatshirt']),
            ('Any hoodie + crewneck + wide-leg pants: 1299 EGP', 'أي هودي + كرو نك + بنطلون واسع بـ 1299 جنيه', 1299, 1,
             array['the-safehouse-h-m-taupe-brown-crew-neck-sweatshirt', 'the-night-shift-wide-leg-sweatpants-black']),
            ('Any hoodie + jacket + crewneck: 1599 EGP', 'أي هودي + جاكيت + كرو نك بـ 1599 جنيه', 1599, 1,
             array['the-decoy-denim-jacket-beige', 'the-safehouse-h-m-taupe-brown-crew-neck-sweatshirt'])
        ) as t(name_en, name_ar, price, hoodie_count, slugs)
    loop
        select array_agg(id order by array_position(offer.slugs, slug::text)) into others
        from products where slug = any(offer.slugs) and deleted_at is null;
        continue when coalesce(cardinality(others), 0) <> cardinality(offer.slugs);
        insert into promotions (name_en, name_ar, automatic, type, value, scope, active)
        values (offer.name_en, offer.name_ar, true, 'SET_PRICE', offer.price, 'ALL', false) returning id into new_id;
        insert into promotion_set_pieces (promotion_id, position, category_id)
        select new_id, n, hoodies from generate_series(1, offer.hoodie_count) n;
        insert into promotion_set_pieces (promotion_id, position, product_id)
        select new_id, offer.hoodie_count + n, id from unnest(others) with ordinality as o(id, n);
        insert into audit_logs (action, entity_type, entity_id, detail)
        values ('PROMOTION_CREATE', 'promotion', new_id::text,
                jsonb_build_object('source', 'Flyway V27', 'setPrice', offer.price));
    end loop;
end $$;

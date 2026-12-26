alter table promotions
    drop constraint promotions_type_check,
    add column buy_qty integer,
    add column free_qty integer,
    add constraint promotions_type_check check (type in ('PERCENT','FIXED','FREE_DELIVERY','BUY_X_GET_Y')),
    add constraint promotion_quantities check (
        (type <> 'BUY_X_GET_Y' and buy_qty is null and free_qty is null)
        or (type = 'BUY_X_GET_Y' and value = 0 and buy_qty is not null and free_qty is not null
            and buy_qty > 0 and free_qty > 0 and buy_qty + free_qty <= 500)
    );

create unique index one_accepted_offer on offers(order_id) where status = 'ACCEPTED';
create index offers_rider on offers(rider_id, status);
create index offers_order on offers(order_id);
create index orders_rider on orders(rider_id, status);
create index orders_customer on orders(customer_id);
create index order_events_order on order_events(order_id);

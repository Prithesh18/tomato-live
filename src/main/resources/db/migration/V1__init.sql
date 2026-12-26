create table users (
  id bigserial primary key,
  email text unique not null,
  password_hash text not null,
  role text not null check (role in ('CUSTOMER','RESTAURANT','RIDER','ADMIN'))
);

create table restaurants (
  user_id bigint primary key references users(id),
  lat double precision not null,
  lng double precision not null
);

create table riders (
  user_id bigint primary key references users(id),
  capacity int not null default 2,
  load int not null default 0,
  check (load >= 0 and load <= capacity)
);

create table orders (
  id bigserial primary key,
  customer_id bigint not null references users(id),
  restaurant_id bigint not null references restaurants(user_id),
  rider_id bigint references riders(user_id),
  status text not null default 'PLACED',
  payment_status text not null default 'PENDING',
  total numeric(10,2) not null,
  items jsonb not null,
  delivery_lat double precision not null,
  delivery_lng double precision not null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);

create table offers (
  id bigserial primary key,
  order_id bigint not null references orders(id),
  rider_id bigint not null references riders(user_id),
  status text not null default 'PENDING',
  expires_at timestamptz not null
);
create unique index one_pending_offer on offers(order_id) where status = 'PENDING';

create table idempotency_keys (
  user_id bigint not null,
  key text not null,
  request_hash text not null,
  response text,
  primary key (user_id, key)
);

create table payment_events (
  event_id text primary key,
  received_at timestamptz not null default now()
);

create table order_events (
  id bigserial primary key,
  order_id bigint not null references orders(id),
  type text not null,
  at timestamptz not null default now()
);

create table jobs (
  id bigserial primary key,
  type text not null,
  order_id bigint not null references orders(id),
  offer_id bigint references offers(id),
  run_at timestamptz not null default now()
);
create index jobs_due on jobs(run_at);

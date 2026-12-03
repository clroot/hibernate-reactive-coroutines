--liquibase formatted sql

--changeset test:1
CREATE TABLE migration_order_items (
    id BIGSERIAL PRIMARY KEY,
    label VARCHAR(255) NOT NULL
);

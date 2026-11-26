-- V4 ran with Flyway's own schema first on the search path, so pg_trgm (the % operator used by
-- fuzzy name search) landed in schema "flyway", invisible to the application. Move it to public.
alter extension pg_trgm set schema public;

\echo '== roles =='
SELECT rolname, rolcanlogin, rolsuper, rolcreatedb, rolcreaterole, rolbypassrls FROM pg_roles WHERE rolname IN ('postgres','fitnessanalyzer','keycloak') ORDER BY rolname;
\echo '== databases =='
SELECT datname, pg_get_userbyid(datdba) AS owner, datacl FROM pg_database WHERE datname IN ('fitnessanalyzer','keycloak') ORDER BY datname;
\echo '== server settings =='
SHOW port; SHOW ssl; SHOW password_encryption; SHOW ssl_cert_file; SHOW ssl_key_file; SHOW ssl_min_protocol_version;
\echo '== current backend TLS =='
SELECT ssl, version, cipher, bits FROM pg_stat_ssl WHERE pid = pg_backend_pid();

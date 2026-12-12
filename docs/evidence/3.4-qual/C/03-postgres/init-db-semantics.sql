\set ON_ERROR_STOP on
CREATE ROLE fitnessanalyzer LOGIN PASSWORD :'cloud_password';
CREATE ROLE keycloak LOGIN PASSWORD :'keycloak_password';
CREATE DATABASE fitnessanalyzer OWNER fitnessanalyzer;
CREATE DATABASE keycloak OWNER keycloak;
REVOKE ALL ON DATABASE fitnessanalyzer FROM PUBLIC;
REVOKE ALL ON DATABASE keycloak FROM PUBLIC;

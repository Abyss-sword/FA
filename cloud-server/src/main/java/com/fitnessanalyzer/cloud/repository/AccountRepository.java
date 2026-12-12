package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.Account;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Account> findByIdentity(String issuer, String subject) {
        return jdbc.sql("""
                        SELECT a.id, a.email, a.display_name, a.status, a.locale, a.timezone,
                               a.created_at, a.updated_at
                        FROM fa_identity_link l
                        JOIN fa_account a ON a.id = l.account_id
                        WHERE l.issuer = :issuer AND l.subject = :subject
                          AND l.revoked_at IS NULL AND l.deleted_at IS NULL
                          AND a.deleted_at IS NULL
                        """)
                .param("issuer", issuer)
                .param("subject", subject)
                .query(this::mapAccount)
                .optional();
    }

    public Optional<Account> findById(UUID accountId) {
        return jdbc.sql("""
                        SELECT id, email, display_name, status, locale, timezone, created_at, updated_at
                        FROM fa_account
                        WHERE id = :id AND deleted_at IS NULL
                        """)
                .param("id", accountId)
                .query(this::mapAccount)
                .optional();
    }

    public void insertAccount(UUID id, String email, String displayName, String locale, String timezone) {
        jdbc.sql("""
                        INSERT INTO fa_account (id, email, display_name, status, locale, timezone)
                        VALUES (:id, :email, :displayName, 'ACTIVE', :locale, :timezone)
                        """)
                .param("id", id)
                .param("email", email)
                .param("displayName", displayName)
                .param("locale", locale)
                .param("timezone", timezone)
                .update();
    }

    public void insertIdentity(UUID id, UUID accountId, String issuer, String subject, String emailAtProvider) {
        jdbc.sql("""
                        INSERT INTO fa_identity_link
                            (id, account_id, issuer, subject, email_at_provider, last_login_at)
                        VALUES (:id, :accountId, :issuer, :subject, :email, now())
                        """)
                .param("id", id)
                .param("accountId", accountId)
                .param("issuer", issuer)
                .param("subject", subject)
                .param("email", emailAtProvider)
                .update();
    }

    public void touchLogin(String issuer, String subject, String emailAtProvider) {
        jdbc.sql("""
                        UPDATE fa_identity_link
                        SET last_login_at = now(),
                            email_at_provider = COALESCE(:email, email_at_provider),
                            updated_at = now()
                        WHERE issuer = :issuer AND subject = :subject
                          AND revoked_at IS NULL AND deleted_at IS NULL
                        """)
                .param("issuer", issuer)
                .param("subject", subject)
                .param("email", emailAtProvider)
                .update();
    }

    public Optional<Account> updateProfile(UUID accountId, String displayName, String locale, String timezone) {
        jdbc.sql("""
                        UPDATE fa_account
                        SET display_name = COALESCE(:displayName, display_name),
                            locale = COALESCE(:locale, locale),
                            timezone = COALESCE(:timezone, timezone),
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id AND deleted_at IS NULL
                        """)
                .param("displayName", displayName)
                .param("locale", locale)
                .param("timezone", timezone)
                .param("id", accountId)
                .update();
        return findById(accountId);
    }

    private Account mapAccount(ResultSet rs, int rowNum) throws SQLException {
        return new Account(
                rs.getObject("id", UUID.class),
                rs.getString("email"),
                rs.getString("display_name"),
                rs.getString("status"),
                rs.getString("locale"),
                rs.getString("timezone"),
                toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    static java.time.Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}

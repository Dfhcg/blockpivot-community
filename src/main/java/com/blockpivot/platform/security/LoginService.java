package com.blockpivot.platform.security;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

/**
 * Account credential verification for the login flow. Returns a generic denial regardless of
 * which check failed (unknown account, locked/closed status, wrong password). Bcrypt migration
 * note: Phase 1 contract requires bcrypt cost=12; PasswordHasher is still the PBKDF2 prototype.
 */
public final class LoginService {
    public record Account(UUID accountId,long authVersion){ }
    @FunctionalInterface public interface VersionLookup { long currentVersion(UUID accountId) throws Exception; }
    private static final String SQL = "SELECT id, password_hash, auth_version, status FROM accounts WHERE lower(email) = lower(?)";
    private final DataSource dataSource;private final VersionLookup versions;
    private static final int MAX_ATTEMPT_LENGTH=256;
    public LoginService(DataSource dataSource,VersionLookup versions){this.dataSource=Objects.requireNonNull(dataSource);this.versions=Objects.requireNonNull(versions);}
    /** Validates email+password and returns the account for session issuance, or null for any denial; DB failures propagate (fail-closed). */
    public Account authenticate(String email,String password) throws SQLException {
        if(email==null||email.isBlank()||email.length()>320||password==null||password.isEmpty()||password.length()>MAX_ATTEMPT_LENGTH)return null;
        UUID accountId=null;long version=0;String storedHash=null;
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(SQL)){
            statement.setString(1,email);
            try(ResultSet rows=statement.executeQuery()){
                if(rows.next()){
                    String status=rows.getString("status");
                    if("active".equals(status)){
                        accountId=rows.getObject("id",UUID.class);
                        version=rows.getLong("auth_version");
                        storedHash=rows.getString("password_hash");
                    }
                }
            }
        }
        // Generic denial path: burn the same verify cost even for unknown accounts to avoid timing probes.
        String hash=storedHash==null?PasswordHasher.hash("timing-equalizer"):storedHash;
        boolean ok=PasswordHasher.verify(password,hash)&&storedHash!=null;
        if(!ok)return null;
        try{if(versions.currentVersion(accountId)!=version)return null;}catch(Exception failure){throw new SQLException("Auth version lookup failed",failure);}
        return new Account(accountId,version);
    }
}

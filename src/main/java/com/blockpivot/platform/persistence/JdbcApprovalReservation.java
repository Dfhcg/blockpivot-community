package com.blockpivot.platform.persistence;

import com.blockpivot.platform.security.AdminApprovalTokens;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** PostgreSQL-backed single-use approval proof reservation. */
public final class JdbcApprovalReservation implements AdminApprovalTokens.ApprovalReservation {
    private final DataSource dataSource;
    public JdbcApprovalReservation(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    @Override public boolean consume(UUID approvalId,Instant expiresAt,Instant now)throws SQLException{
        if(approvalId==null||expiresAt==null||now==null||!expiresAt.isAfter(now))throw new IllegalArgumentException("Invalid approval reservation");
        try(Connection connection=dataSource.getConnection()){
            boolean oldAuto=connection.getAutoCommit();
            try{
                connection.setAutoCommit(false);boolean inserted;
                try(PreparedStatement ps=connection.prepareStatement("INSERT INTO approval_uses (approval_id, expires_at) VALUES (?, ?) ON CONFLICT (approval_id) DO NOTHING")){
                    ps.setObject(1,approvalId);ps.setTimestamp(2,Timestamp.from(expiresAt));inserted=ps.executeUpdate()==1;
                }
                connection.commit();return inserted;
            }catch(SQLException e){try{connection.rollback();}catch(SQLException rollback){e.addSuppressed(rollback);}throw e;}
            finally{connection.setAutoCommit(oldAuto);}
        }
    }
}

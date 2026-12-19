package com.blockpivot.platform.persistence;

import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class JdbcApprovalReservationTest {
    @Test void mapsUniqueInsertToSingleUseDecision() throws Exception {
        AtomicInteger rows=new AtomicInteger(1);var store=new JdbcApprovalReservation(mockSource(rows));Instant now=Instant.parse("2026-12-16T00:00:00Z");UUID id=UUID.randomUUID();
        assertTrue(store.consume(id,now.plusSeconds(60),now));rows.set(0);assertFalse(store.consume(id,now.plusSeconds(60),now));
    }
    private static DataSource mockSource(AtomicInteger rows){return (DataSource)Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(p,m,a)->m.getName().equals("getConnection")?Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(cp,cm,ca)->cm.getName().equals("getAutoCommit")?true:cm.getName().equals("prepareStatement")?Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(sp,sm,sa)->sm.getName().equals("executeUpdate")?rows.get():defaultValue(sm.getReturnType())):defaultValue(cm.getReturnType())):defaultValue(m.getReturnType()));}
    private static Object defaultValue(Class<?> c){if(!c.isPrimitive())return null;if(c==boolean.class)return false;if(c==int.class)return 0;return null;}
}

package com.blockpivot.platform.persistence;

import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class JdbcNonceRepositoryTest {
    @Test void returnsInsertConflictAsReplay() throws Exception {
        var rows=new AtomicInteger(1); var repo=new JdbcNonceRepository(dataSource(rows));
        assertTrue(repo.consume("key_1",new byte[32],Instant.parse("2026-12-16T00:10:00Z"),Instant.parse("2026-12-16T00:00:00Z")));
        rows.set(0);
        assertFalse(repo.consume("key_1",new byte[32],Instant.parse("2026-12-16T00:10:00Z"),Instant.parse("2026-12-16T00:00:00Z")));
        assertThrows(IllegalArgumentException.class,()->repo.consume("key_1",new byte[31],Instant.parse("2026-12-16T00:10:00Z"),Instant.parse("2026-12-16T00:00:00Z")));
    }
    private static DataSource dataSource(AtomicInteger rows){
        return (DataSource)Proxy.newProxyInstance(DataSource.class.getClassLoader(),new Class<?>[]{DataSource.class},(proxy,method,args)->{
            if(method.getName().equals("getConnection"))return Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(cp,cm,ca)->{
                if(cm.getName().equals("getAutoCommit"))return true;
                if(cm.getName().equals("prepareStatement"))return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(sp,sm,sa)->sm.getName().equals("executeUpdate")?rows.get():defaultValue(sm.getReturnType()));
                return defaultValue(cm.getReturnType());
            });
            return defaultValue(method.getReturnType());
        });
    }
    private static Object defaultValue(Class<?> type){if(!type.isPrimitive())return null;if(type==boolean.class)return false;if(type==int.class)return 0;if(type==long.class)return 0L;return null;}
}

/*
 * Copyright (c) 2004, PostgreSQL Global Development Group
 * See the LICENSE file in the project root for more information.
 */

package org.postgresql.test.jdbc2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import org.postgresql.PGConnection;
import org.postgresql.PGProperty;
import org.postgresql.copy.CopyManager;
import org.postgresql.core.PGStream;
import org.postgresql.core.QueryExecutor;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.jdbc.PgConnection;
import org.postgresql.test.TestUtil;
import org.postgresql.test.jdbc2.optional.BaseDataSourceTest;
import org.postgresql.util.PSQLState;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.StringReader;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;

/**
 * TestCase to test the internal functionality of org.postgresql.jdbc2.Connection and it's
 * superclass.
 */
class ConnectionTest {
  private Connection con;

  @BeforeAll
  static void createTables() throws Exception {
    try (Connection conn = TestUtil.openDB()) {
      TestUtil.createTable(conn, "test_a", "imagename name,image oid,id int4");
      TestUtil.createTable(conn, "test_c", "source text,cost money,imageid int4");
    }
  }

  @AfterAll
  static void dropTables() throws Exception {
    try (Connection conn = TestUtil.openDB()) {
      TestUtil.dropTable(conn, "test_a");
      TestUtil.dropTable(conn, "test_c");
    }
  }

  // Set up the fixture for this testcase: the tables for this test.
  @BeforeEach
  void setUp() throws Exception {
    con = TestUtil.openDB();
    TestUtil.execute(con, "TRUNCATE test_a, test_c");
  }

  // Tear down the fixture for this test case.
  @AfterEach
  void tearDown() throws Exception {
    TestUtil.closeDB(con);
  }

  /*
   * Tests the two forms of createStatement()
   */
  @Test
  void createStatement() throws Exception {
    con = TestUtil.openDB();

    // A standard Statement
    Statement stat = con.createStatement();
    assertNotNull(stat);
    stat.close();

    // Ask for Updateable ResultSets
    stat = con.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_UPDATABLE);
    assertNotNull(stat);
    stat.close();
  }

  /*
   * Tests the two forms of prepareStatement()
   */
  @Test
  void prepareStatement() throws Exception {
    con = TestUtil.openDB();

    String sql = "select source,cost,imageid from test_c";

    // A standard Statement
    PreparedStatement stat = con.prepareStatement(sql);
    assertNotNull(stat);
    stat.close();

    // Ask for Updateable ResultSets
    stat = con.prepareStatement(sql, ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_UPDATABLE);
    assertNotNull(stat);
    stat.close();
  }

  /*
   * Put the test for createPrepareCall here
   */
  @Test
  void prepareCall() {
  }

  /*
   * Test nativeSQL
   */
  @Test
  void nativeSQL() throws Exception {
    // test a simple escape
    con = TestUtil.openDB();
    assertEquals("DATE '2005-01-24'", con.nativeSQL("{d '2005-01-24'}"));
  }

  /*
   * Test autoCommit (both get & set)
   */
  @Test
  void transactions() throws Exception {
    con = TestUtil.openDB();
    Statement st;
    ResultSet rs;

    // Turn it off
    con.setAutoCommit(false);
    assertFalse(con.getAutoCommit());

    // Turn it back on
    con.setAutoCommit(true);
    assertTrue(con.getAutoCommit());

    // Now test commit
    st = con.createStatement();
    st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)");

    con.setAutoCommit(false);

    // Now update image to 9876 and commit
    st.executeUpdate("update test_a set image=9876 where id=5678");
    con.commit();
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1));
    rs.close();

    // Now try to change it but rollback
    st.executeUpdate("update test_a set image=1111 where id=5678");
    con.rollback();
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1)); // Should not change!
    rs.close();

    TestUtil.closeDB(con);
  }

  /*
   * Tests for session and transaction read only behavior with "always" read only mode.
   */
  @Test
  void readOnly_always() throws Exception {
    final Properties props = new Properties();
    PGProperty.READ_ONLY_MODE.set(props, "always");
    con = TestUtil.openDB(props);
    Statement st;
    ResultSet rs;

    con.setAutoCommit(true);
    con.setReadOnly(true);
    assertTrue(con.getAutoCommit());
    assertTrue(con.isReadOnly());

    // Now test insert with auto commit true and read only
    st = con.createStatement();
    try {
      st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)");
      fail("insert should have failed when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
    }

    con.setAutoCommit(false);

    // auto commit false and read only
    try {
      st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)");
      fail("insert should have failed when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
    }

    try {
      con.setReadOnly(false);
      fail("cannot set read only during transaction");
    } catch (SQLException e) {
      assertEquals(PSQLState.ACTIVE_SQL_TRANSACTION.getState(), e.getSQLState(), "Expecting <<cannot change transaction read-only>>");
    }

    // end the transaction
    con.rollback();

    // disable read only
    con.setReadOnly(false);

    assertEquals(1, st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)"));

    // Now update image to 9876 and commit
    st.executeUpdate("update test_a set image=9876 where id=5678");
    con.commit();

    // back to read only for successful query
    con.setReadOnly(true);
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1));
    rs.close();

    // Now try to change with auto commit false
    try {
      st.executeUpdate("update test_a set image=1111 where id=5678");
      fail("update should fail when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
      con.rollback();
    }

    // test that value did not change
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1)); // Should not change!
    rs.close();

    // repeat attempt to change with auto commit true
    con.setAutoCommit(true);

    try {
      st.executeUpdate("update test_a set image=1111 where id=5678");
      fail("update should fail when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
    }

    // test that value did not change
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1)); // Should not change!
    rs.close();

    TestUtil.closeDB(con);
  }

  /*
   * Tests for session and transaction read only behavior with "ignore" read only mode.
   */
  @Test
  void readOnly_ignore() throws Exception {
    final Properties props = new Properties();
    PGProperty.READ_ONLY_MODE.set(props, "ignore");
    con = TestUtil.openDB(props);
    Statement st;
    ResultSet rs;

    con.setAutoCommit(true);
    con.setReadOnly(true);
    assertTrue(con.getAutoCommit());
    assertTrue(con.isReadOnly());

    // Now test insert with auto commit true and read only
    st = con.createStatement();
    assertEquals(1, st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)"));
    con.setAutoCommit(false);

    // Now update image to 9876 and commit
    st.executeUpdate("update test_a set image=9876 where id=5678");

    // back to read only for successful query
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1));
    rs.close();

    con.rollback();

    // test that value did not change
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(1234, rs.getInt(1)); // Should not change!
    rs.close();

    TestUtil.closeDB(con);
  }

  /*
   * Tests for session and transaction read only behavior with "transaction" read only mode.
   */
  @Test
  void readOnly_transaction() throws Exception {
    final Properties props = new Properties();
    PGProperty.READ_ONLY_MODE.set(props, "transaction");
    con = TestUtil.openDB(props);
    Statement st;
    ResultSet rs;

    con.setAutoCommit(false);
    con.setReadOnly(true);
    assertFalse(con.getAutoCommit());
    assertTrue(con.isReadOnly());

    // Test insert with auto commit false and read only
    st = con.createStatement();
    try {
      st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)");
      fail("insert should have failed when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
    }

    con.rollback();

    con.setAutoCommit(true);
    assertTrue(con.isReadOnly());
    //with autocommit true and read only, can still insert
    assertEquals(1, st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)"));

    // Now update image to 9876
    st.executeUpdate("update test_a set image=9876 where id=5678");

    //successful query
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1));
    rs.close();

    con.setAutoCommit(false);
    // Now try to change with auto commit false
    try {
      st.executeUpdate("update test_a set image=1111 where id=5678");
      fail("update should fail when read only");
    } catch (SQLException e) {
      assertStringContains(e.getMessage(), "read-only");
    }

    con.rollback();

    // test that value did not change
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(9876, rs.getInt(1)); // Should not change!
    rs.close();

    // repeat attempt to change with auto commit true
    con.setAutoCommit(true);

    assertEquals(1, st.executeUpdate("update test_a set image=1111 where id=5678"));

    // test that value did not change
    rs = st.executeQuery("select image from test_a where id=5678");
    assertTrue(rs.next());
    assertEquals(1111, rs.getInt(1)); // Should not change!
    rs.close();

    TestUtil.closeDB(con);
  }

  /*
   * Tests for the transactionIsolationMode connection property.
   */

  static Stream<Arguments> isolationLevels() {
    return Stream.of(
        Arguments.of(Connection.TRANSACTION_READ_UNCOMMITTED, "read uncommitted"),
        Arguments.of(Connection.TRANSACTION_READ_COMMITTED, "read committed"),
        Arguments.of(Connection.TRANSACTION_REPEATABLE_READ, "repeatable read"),
        Arguments.of(Connection.TRANSACTION_SERIALIZABLE, "serializable"));
  }

  /**
   * The modes that send the isolation level with BEGIN, for each of the four levels.
   */
  static Stream<Arguments> isolationModesAndLevels() {
    return Stream.of("transaction", "always").flatMap(mode -> isolationLevels()
        .map(level -> Arguments.of(mode, level.get()[0], level.get()[1])));
  }

  private static Properties isolationModeProperties(String mode) {
    Properties props = new Properties();
    PGProperty.TRANSACTION_ISOLATION_MODE.set(props, mode);
    return props;
  }

  private static String querySingleString(Connection conn, String sql) throws SQLException {
    try (Statement st = conn.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      assertTrue(rs.next());
      return rs.getString(1);
    }
  }

  /**
   * In the default "session" mode the level is set for the session, which is what the property
   * keeps for every connection that does not opt in.
   */
  @ParameterizedTest(name = "level={1}")
  @MethodSource("isolationLevels")
  void transactionIsolationMode_sessionSetsTheSession(int level, String serverLevel)
      throws Exception {
    try (Connection conn = TestUtil.openDB()) {
      conn.setTransactionIsolation(level);
      assertEquals(level, conn.getTransactionIsolation());

      // The session level applies to the implicit transaction of a statement run in autocommit mode
      assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"));

      // and to a transaction that the driver begins
      conn.setAutoCommit(false);
      assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
      assertEquals(serverLevel, querySingleString(conn, "show default_transaction_isolation"));
    }
  }

  /**
   * In the "transaction" and "always" modes the driver sends the level with {@code BEGIN}, so it is
   * read back from inside the transaction. Every level is checked, because the four are told apart
   * by the statement alone.
   */
  @ParameterizedTest(name = "mode={0} level={2}")
  @MethodSource("isolationModesAndLevels")
  void transactionIsolationMode_levelIsSentWithBegin(String mode, int level, String serverLevel)
      throws Exception {
    try (Connection conn = TestUtil.openDB(isolationModeProperties(mode))) {
      String sessionLevelBefore = querySingleString(conn, "show default_transaction_isolation");

      conn.setAutoCommit(false);
      conn.setTransactionIsolation(level);
      assertEquals(level, conn.getTransactionIsolation());

      // The first statement of the transaction begins it with BEGIN ISOLATION LEVEL <level>
      assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"));
      conn.rollback();

      // So does the first statement of the next transaction
      assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"));
      conn.rollback();

      // "transaction" leaves the session alone, "always" sets the session as well
      assertEquals("always".equals(mode) ? serverLevel : sessionLevelBefore,
          querySingleString(conn, "show default_transaction_isolation"));
    }
  }

  /**
   * The level sent with {@code BEGIN} cannot reach a statement that runs in autocommit mode: the
   * server runs it in an implicit transaction that the driver does not begin. "always" covers that
   * case by setting the session as well. In "transaction" mode the level is reported as set and is
   * not applied to such a statement.
   */
  @Test
  void transactionIsolationMode_autocommit() throws Exception {
    try (Connection conn = TestUtil.openDB(isolationModeProperties("transaction"))) {
      String serverDefault = querySingleString(conn, "show transaction_isolation");

      conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      assertEquals(Connection.TRANSACTION_SERIALIZABLE, conn.getTransactionIsolation());
      assertEquals(serverDefault, querySingleString(conn, "show transaction_isolation"));

      // A transaction begun by the driver still runs at the level
      conn.setAutoCommit(false);
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
    }

    try (Connection conn = TestUtil.openDB(isolationModeProperties("always"))) {
      conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));

      conn.setAutoCommit(false);
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
    }
  }

  /**
   * Until the application sets a level the driver must not send one, so that the server's
   * {@code default_transaction_isolation} is kept. Here the server connection is told to default to
   * serializable.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"transaction", "always"})
  void transactionIsolationMode_serverDefaultUntilLevelIsSet(String mode) throws Exception {
    Properties props = isolationModeProperties(mode);
    PGProperty.OPTIONS.set(props, "-c default_transaction_isolation=serializable");
    try (Connection conn = TestUtil.openDB(props)) {
      assertEquals(Connection.TRANSACTION_SERIALIZABLE, conn.getTransactionIsolation());

      conn.setAutoCommit(false);
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();

      // Only a level that the application sets is sent
      conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
      assertEquals("read committed", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
    }
  }

  /**
   * {@code readOnlyMode=transaction} and {@code readOnlyMode=always} combine with a level when
   * autocommit is off: the transaction begins with {@code BEGIN ISOLATION LEVEL <level> READ ONLY}.
   */
  @ParameterizedTest(name = "mode={0} level={2}")
  @MethodSource("isolationModesAndLevels")
  void transactionIsolationMode_withReadOnlyTransaction(String mode, int level, String serverLevel)
      throws Exception {
    for (String readOnlyMode : new String[]{"transaction", "always"}) {
      String caseName = "readOnlyMode=" + readOnlyMode;
      Properties props = isolationModeProperties(mode);
      PGProperty.READ_ONLY_MODE.set(props, readOnlyMode);
      try (Connection conn = TestUtil.openDB(props)) {
        conn.setAutoCommit(false);
        conn.setReadOnly(true);
        conn.setTransactionIsolation(level);

        assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"), caseName);
        assertEquals("on", querySingleString(conn, "show transaction_read_only"), caseName);

        SQLException e = assertThrows(SQLException.class, () -> {
          try (Statement st = conn.createStatement()) {
            st.executeUpdate("insert into test_a (imagename,image,id) values ('ro',1,1)");
          }
        }, caseName);
        // read_only_sql_transaction
        assertEquals("25006", e.getSQLState(), caseName);
        conn.rollback();

        conn.setReadOnly(false);
        assertEquals(serverLevel, querySingleString(conn, "show transaction_isolation"), caseName);
        assertEquals("off", querySingleString(conn, "show transaction_read_only"), caseName);
        conn.rollback();
      }
    }
  }

  /**
   * {@code getTransactionIsolation()} has to refuse a closed connection in every mode.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"session", "transaction", "always"})
  void transactionIsolationMode_getTransactionIsolationOnClosedConnection(String mode)
      throws Exception {
    Connection conn = TestUtil.openDB(isolationModeProperties(mode));
    conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
    conn.close();

    SQLException e = assertThrows(SQLException.class, conn::getTransactionIsolation);
    assertEquals(PSQLState.CONNECTION_DOES_NOT_EXIST.getState(), e.getSQLState());
  }

  /**
   * The level cannot be changed in the middle of a transaction in any mode.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"session", "transaction", "always"})
  void transactionIsolationMode_cannotBeChangedInsideTransaction(String mode) throws Exception {
    try (Connection conn = TestUtil.openDB(isolationModeProperties(mode))) {
      conn.setAutoCommit(false);
      querySingleString(conn, "show transaction_isolation");

      SQLException e = assertThrows(SQLException.class,
          () -> conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE));
      assertEquals(PSQLState.ACTIVE_SQL_TRANSACTION.getState(), e.getSQLState());
      conn.rollback();
    }
  }

  /**
   * {@code CopyManager} opens the transaction with a {@code BEGIN} of its own when autocommit is
   * off, so the level has to reach that statement as well.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"transaction", "always"})
  void transactionIsolationMode_copyTransaction(String mode) throws Exception {
    try (Connection conn = TestUtil.openDB(isolationModeProperties(mode))) {
      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      CopyManager copyManager = ((PGConnection) conn).getCopyAPI();

      copyManager.copyOut("COPY test_a TO STDOUT", new StringWriter());
      // The copy ran in a transaction that is still open
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();

      copyManager.copyIn("COPY test_a FROM STDIN", new StringReader("isolation\t1\t1\n"));
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
    }
  }

  /**
   * The level is not only reported by the server: a transaction that began SERIALIZABLE fails with
   * a serialization failure where READ COMMITTED would have waited for the concurrent commit and
   * then succeeded.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"transaction", "always"})
  void transactionIsolationMode_serializableIsEnforced(String mode) throws Exception {
    try (Connection con1 = TestUtil.openDB(isolationModeProperties(mode));
        Connection con2 = TestUtil.openDB(isolationModeProperties(mode))) {
      con1.setAutoCommit(false);
      con2.setAutoCommit(false);
      try (Statement st = con1.createStatement()) {
        st.executeUpdate("insert into test_a (imagename,image,id) values ('comttest',1234,5678)");
      }
      con1.commit();

      con1.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      con2.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);

      try (Statement st = con1.createStatement()) {
        st.executeUpdate("update test_a set image = 9876 where id = 5678");
      }
      // The second transaction takes its snapshot before the first one commits
      try (Statement st = con2.createStatement();
          ResultSet rs = st.executeQuery("select * from test_a where id = 5678")) {
        assertTrue(rs.next());
      }
      con1.commit();

      SQLException e = assertThrows(SQLException.class, () -> {
        try (Statement st = con2.createStatement()) {
          st.executeUpdate("update test_a set image = 1111 where id = 5678");
        }
      });
      assertEquals(PSQLState.SERIALIZATION_FAILURE.getState(), e.getSQLState());
      con2.rollback();
    }
  }

  /**
   * With a savepoint before each statement and with queries sent through the simple query protocol,
   * the transaction keeps its level across a failed statement that is recovered from.
   */
  @ParameterizedTest(name = "mode={0}")
  @ValueSource(strings = {"transaction", "always"})
  void transactionIsolationMode_withSimpleQueryModeAndAutosave(String mode) throws Exception {
    Properties props = isolationModeProperties(mode);
    PGProperty.PREFER_QUERY_MODE.set(props, "simple");
    PGProperty.AUTOSAVE.set(props, "always");
    try (Connection conn = TestUtil.openDB(props)) {
      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      assertEquals("repeatable read", querySingleString(conn, "show transaction_isolation"));

      assertThrows(SQLException.class, () -> {
        try (Statement st = conn.createStatement()) {
          st.executeQuery("SELECT 1/0");
        }
      });
      assertEquals("repeatable read", querySingleString(conn, "show transaction_isolation"));
      conn.commit();
    }
  }

  /**
   * The value of the property is matched without regard to case, and a value that is not known
   * keeps the default "session" behaviour.
   */
  @Test
  void transactionIsolationMode_propertyValue() throws Exception {
    try (Connection conn = TestUtil.openDB(isolationModeProperties("Transaction"))) {
      String sessionLevel = querySingleString(conn, "show default_transaction_isolation");

      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
      assertEquals(sessionLevel, querySingleString(conn, "show default_transaction_isolation"));
      conn.rollback();
    }

    try (Connection conn = TestUtil.openDB(isolationModeProperties("unknown"))) {
      conn.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      // The session was set, as in "session" mode
      assertEquals("serializable", querySingleString(conn, "show transaction_isolation"));
    }
  }

  @Test
  void transactionIsolationMode_dataSourceProperty() throws Exception {
    PGSimpleDataSource dataSource = new PGSimpleDataSource();
    BaseDataSourceTest.setupDataSource(dataSource);
    dataSource.setTransactionIsolationMode("transaction");
    try (Connection conn = dataSource.getConnection()) {
      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
      assertEquals("repeatable read", querySingleString(conn, "show transaction_isolation"));
      conn.rollback();
    }
  }

  /*
   * Simple test to see if isClosed works.
   */
  @Test
  void isClosed() throws Exception {
    con = TestUtil.openDB();

    // Should not say closed
    assertFalse(con.isClosed());

    TestUtil.closeDB(con);

    // Should now say closed
    assertTrue(con.isClosed());
  }

  /*
   * Test the warnings system
   */
  @Test
  void warnings() throws Exception {
    con = TestUtil.openDB();

    String testStr = "This Is OuR TeSt message";

    // The connection must be ours!
    assertTrue(con instanceof PGConnection);

    // Clear any existing warnings
    con.clearWarnings();

    // Set the test warning
    ((PgConnection) con).addWarning(new SQLWarning(testStr));

    // Retrieve it
    SQLWarning warning = con.getWarnings();
    assertNotNull(warning);
    assertEquals(testStr, warning.getMessage());

    // Finally test clearWarnings() this time there must be something to delete
    con.clearWarnings();
    assertNull(con.getWarnings());

    TestUtil.closeDB(con);
  }

  /*
   * Transaction Isolation Levels
   */
  @Test
  void transactionIsolation() throws Exception {
    con = TestUtil.openDB();

    int defaultLevel = con.getTransactionIsolation();

    // Begin a transaction
    con.setAutoCommit(false);

    // The isolation level should not have changed
    assertEquals(defaultLevel, con.getTransactionIsolation());

    // Now run some tests with autocommit enabled.
    con.setAutoCommit(true);

    assertEquals(defaultLevel, con.getTransactionIsolation());

    con.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
    assertEquals(Connection.TRANSACTION_SERIALIZABLE, con.getTransactionIsolation());

    con.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    assertEquals(Connection.TRANSACTION_READ_COMMITTED, con.getTransactionIsolation());

    // Test if a change of isolation level before beginning the
    // transaction affects the isolation level inside the transaction.
    con.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
    assertEquals(Connection.TRANSACTION_SERIALIZABLE, con.getTransactionIsolation());
    con.setAutoCommit(false);
    assertEquals(Connection.TRANSACTION_SERIALIZABLE, con.getTransactionIsolation());
    con.setAutoCommit(true);
    assertEquals(Connection.TRANSACTION_SERIALIZABLE, con.getTransactionIsolation());
    con.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    assertEquals(Connection.TRANSACTION_READ_COMMITTED, con.getTransactionIsolation());
    con.setAutoCommit(false);
    assertEquals(Connection.TRANSACTION_READ_COMMITTED, con.getTransactionIsolation());
    con.commit();

    // Test that getTransactionIsolation() does not actually start a new txn.
    // Shouldn't start a new transaction.
    con.getTransactionIsolation();
    // Should be ok -- we're not in a transaction.
    con.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
    // Should still be ok.
    con.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);

    // Test that we can't change isolation mid-transaction
    Statement stmt = con.createStatement();
    stmt.executeQuery("SELECT 1"); // Start transaction.
    stmt.close();

    try {
      con.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
      fail("Expected an exception when changing transaction isolation mid-transaction");
    } catch (SQLException e) {
      // Ok.
    }

    con.rollback();
    TestUtil.closeDB(con);
  }

  /*
   * JDBC2 Type mappings
   */
  @Test
  void typeMaps() throws Exception {
    con = TestUtil.openDB();

    // preserve the current map
    Map<String, Class<?>> oldmap = con.getTypeMap();

    // now change it for an empty one
    Map<String, Class<?>> newmap = new HashMap<>();
    con.setTypeMap(newmap);
    assertEquals(newmap, con.getTypeMap());

    // restore the old one
    con.setTypeMap(oldmap);
    assertEquals(oldmap, con.getTypeMap());

    TestUtil.closeDB(con);
  }

  /**
   * Closing a Connection more than once is not an error.
   */
  @Test
  void doubleClose() throws Exception {
    con = TestUtil.openDB();
    con.close();
    con.close();
  }

  /**
   * Make sure that type map is empty and not null
   */
  @Test
  void getTypeMapEmpty() throws Exception {
    con = TestUtil.openDB();
    Map typeMap = con.getTypeMap();
    assertNotNull(typeMap);
    assertTrue(typeMap.isEmpty(), "TypeMap should be empty");
    con.close();
  }

  @Test
  void pGStreamSettings() throws Exception {
    con = TestUtil.openDB();
    QueryExecutor queryExecutor = ((PgConnection) con).getQueryExecutor();

    Field f = queryExecutor.getClass().getSuperclass().getDeclaredField("pgStream");
    f.setAccessible(true);
    PGStream pgStream = (PGStream) f.get(queryExecutor);
    pgStream.setNetworkTimeout(1000);
    pgStream.getSocket().setKeepAlive(true);
    pgStream.getSocket().setSendBufferSize(8192);
    pgStream.getSocket().setReceiveBufferSize(2048);
    PGStream newStream = new PGStream(pgStream, 10);
    assertEquals(1000, newStream.getSocket().getSoTimeout());
    assertEquals(2048, newStream.getSocket().getReceiveBufferSize());
    assertEquals(8192, newStream.getSocket().getSendBufferSize());
    assertTrue(newStream.getSocket().getKeepAlive());

    TestUtil.closeDB(con);
  }

  private static void assertStringContains(String orig, String toContain) {
    if (!orig.contains(toContain)) {
      fail("expected [" + orig + ']' + "to contain [" + toContain + "].");
    }
  }
}

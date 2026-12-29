package lab.mix.legacy;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import tools.jackson.databind.json.JsonMapper;

/** A JSON type handler with Jackson 3. Only the import and the catch blocks differ from the old. */
public class ExtraHandler extends BaseTypeHandler<Extra> {
  public static JsonMapper json = JsonMapper.shared();

  @Override
  public void setNonNullParameter(PreparedStatement ps, int i, Extra extra, JdbcType type)
      throws SQLException {
    ps.setString(i, json.writeValueAsString(extra));
  }

  @Override
  public Extra getNullableResult(ResultSet rs, String column) throws SQLException {
    return read(rs.getString(column));
  }

  @Override
  public Extra getNullableResult(ResultSet rs, int column) throws SQLException {
    return read(rs.getString(column));
  }

  @Override
  public Extra getNullableResult(CallableStatement cs, int column) throws SQLException {
    return read(cs.getString(column));
  }

  private static Extra read(String text) {
    return text == null ? null : json.readValue(text, Extra.class);
  }
}

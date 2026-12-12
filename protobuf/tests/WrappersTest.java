/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import static org.junit.Assert.assertThrows;

import com.google.protobuf.BoolValue;
import com.google.protobuf.ByteString;
import com.google.protobuf.BytesValue;
import com.google.protobuf.DoubleValue;
import com.google.protobuf.FloatValue;
import com.google.protobuf.Int32Value;
import com.google.protobuf.Int64Value;
import com.google.protobuf.StringValue;
import com.google.protobuf.UInt32Value;
import com.google.protobuf.UInt64Value;

/** Tests for {@code google/protobuf/wrappers.proto} static {@code of(...)} factory methods. */
public class WrappersTest extends ProtobufTest {

  public void testDoubleValueOf() {
    double[] values = {
      0.0,
      -0.0,
      12.25,
      -12.25,
      Math.PI,
      Double.MIN_VALUE,
      Double.MAX_VALUE,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
    };
    for (double v : values) {
      DoubleValue wrapped = DoubleValue.of(v);
      assertEquals(DoubleValue.newBuilder().setValue(v).build(), wrapped);
      assertEquals(Double.doubleToLongBits(v), Double.doubleToLongBits(wrapped.getValue()));
    }
    assertTrue(Double.isNaN(DoubleValue.of(Double.NaN).getValue()));
  }

  public void testFloatValueOf() {
    float[] values = {
      0.0f,
      -0.0f,
      11.5f,
      -11.5f,
      (float) Math.PI,
      Float.MIN_VALUE,
      Float.MAX_VALUE,
      Float.POSITIVE_INFINITY,
      Float.NEGATIVE_INFINITY,
    };
    for (float v : values) {
      FloatValue wrapped = FloatValue.of(v);
      assertEquals(FloatValue.newBuilder().setValue(v).build(), wrapped);
      assertEquals(Float.floatToIntBits(v), Float.floatToIntBits(wrapped.getValue()));
    }
    assertTrue(Float.isNaN(FloatValue.of(Float.NaN).getValue()));
  }

  public void testInt64ValueOf() {
    long[] values = {0L, 42L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x1_0000_0001L};
    for (long v : values) {
      Int64Value wrapped = Int64Value.of(v);
      assertEquals(Int64Value.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
  }

  public void testUInt64ValueOf() {
    long[] values = {0L, 42L, -1L, Long.MIN_VALUE, Long.MAX_VALUE, 0x1_0000_0001L};
    for (long v : values) {
      UInt64Value wrapped = UInt64Value.of(v);
      assertEquals(UInt64Value.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
  }

  public void testInt32ValueOf() {
    int[] values = {0, 42, -1, Integer.MIN_VALUE, Integer.MAX_VALUE};
    for (int v : values) {
      Int32Value wrapped = Int32Value.of(v);
      assertEquals(Int32Value.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
  }

  public void testUInt32ValueOf() {
    int[] values = {0, 42, -1, Integer.MIN_VALUE, Integer.MAX_VALUE};
    for (int v : values) {
      UInt32Value wrapped = UInt32Value.of(v);
      assertEquals(UInt32Value.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
  }

  public void testBoolValueOf() {
    assertEquals(BoolValue.newBuilder().setValue(true).build(), BoolValue.of(true));
    assertTrue(BoolValue.of(true).getValue());
    assertEquals(BoolValue.newBuilder().setValue(false).build(), BoolValue.of(false));
    assertFalse(BoolValue.of(false).getValue());
  }

  public void testStringValueOf() {
    String[] values = {"", "hello", "你好\uD83C\uDF0D"};
    for (String v : values) {
      StringValue wrapped = StringValue.of(v);
      assertEquals(StringValue.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
    assertThrows(NullPointerException.class, () -> StringValue.of(null));
  }

  public void testBytesValueOf() {
    ByteString[] values = {
      ByteString.EMPTY,
      ByteString.copyFromUtf8("hello"),
      ByteString.copyFrom(new byte[] {0x00, 0x01, (byte) 0xFE, (byte) 0xFF}),
    };
    for (ByteString v : values) {
      BytesValue wrapped = BytesValue.of(v);
      assertEquals(BytesValue.newBuilder().setValue(v).build(), wrapped);
      assertEquals(v, wrapped.getValue());
    }
    assertThrows(NullPointerException.class, () -> BytesValue.of(null));
  }
}

#include "protocol.h"

#include <cstdint>
#include <cstring>
#include <limits>

namespace vlx {

int PhysicalPixels(int logical, int scale_permille) {
  if (logical <= 0 || scale_permille <= 0) return 0;
  const int64_t physical = (int64_t(logical) * scale_permille + 500) / 1000;
  if (physical <= 0 || physical > std::numeric_limits<int32_t>::max()) return 0;
  return int(physical);
}

bool BodyReader::Require(size_t count) {
  if (!ok_ || pos_ + count > body_.size()) {
    ok_ = false;
    return false;
  }
  return true;
}

uint8_t BodyReader::U8() {
  if (!Require(1)) {
    return 0;
  }
  return body_[pos_++];
}

uint16_t BodyReader::U16() {
  if (!Require(2)) {
    return 0;
  }
  uint16_t value = uint16_t(body_[pos_] << 8 | body_[pos_ + 1]);
  pos_ += 2;
  return value;
}

int32_t BodyReader::I32() {
  if (!Require(4)) {
    return 0;
  }
  uint32_t value = uint32_t(body_[pos_]) << 24 | uint32_t(body_[pos_ + 1]) << 16 |
                   uint32_t(body_[pos_ + 2]) << 8 | uint32_t(body_[pos_ + 3]);
  pos_ += 4;
  return int32_t(value);
}

int64_t BodyReader::I64() {
  if (!Require(8)) {
    return 0;
  }
  uint64_t value = 0;
  for (int i = 0; i < 8; i++) {
    value = value << 8 | uint64_t(body_[pos_ + size_t(i)]);
  }
  pos_ += 8;
  return int64_t(value);
}

// Floats are sent verbatim as 8 IEEE-754 bytes; both sides share the same representation
// with no decimal conversion.
double BodyReader::F64() {
  int64_t bits = I64();
  double value = 0;
  memcpy(&value, &bits, sizeof(value));
  return value;
}

std::string BodyReader::Str() {
  int32_t length = I32();
  if (length < 0 || !Require(size_t(length))) {
    ok_ = false;
    return std::string();
  }
  std::string value(reinterpret_cast<const char*>(body_.data() + pos_), size_t(length));
  pos_ += size_t(length);
  return value;
}

std::vector<uint8_t> BodyReader::Bytes() {
  int32_t length = I32();
  if (length < 0 || !Require(size_t(length))) {
    ok_ = false;
    return std::vector<uint8_t>();
  }
  std::vector<uint8_t> value(body_.begin() + long(pos_), body_.begin() + long(pos_) + length);
  pos_ += size_t(length);
  return value;
}

BodyWriter& BodyWriter::U8(uint8_t value) {
  buffer_.push_back(value);
  return *this;
}

BodyWriter& BodyWriter::U16(uint16_t value) {
  buffer_.push_back(uint8_t(value >> 8));
  buffer_.push_back(uint8_t(value));
  return *this;
}

BodyWriter& BodyWriter::I32(int32_t value) {
  uint32_t bits = uint32_t(value);
  buffer_.push_back(uint8_t(bits >> 24));
  buffer_.push_back(uint8_t(bits >> 16));
  buffer_.push_back(uint8_t(bits >> 8));
  buffer_.push_back(uint8_t(bits));
  return *this;
}

BodyWriter& BodyWriter::I64(int64_t value) {
  uint64_t bits = uint64_t(value);
  for (int i = 7; i >= 0; i--) {
    buffer_.push_back(uint8_t(bits >> (i * 8)));
  }
  return *this;
}

BodyWriter& BodyWriter::F64(double value) {
  int64_t bits = 0;
  memcpy(&bits, &value, sizeof(bits));
  return I64(bits);
}

BodyWriter& BodyWriter::Str(const std::string& value) {
  I32(int32_t(value.size()));
  buffer_.insert(buffer_.end(), value.begin(), value.end());
  return *this;
}

BodyWriter& BodyWriter::Bytes(const std::vector<uint8_t>& value) {
  I32(int32_t(value.size()));
  buffer_.insert(buffer_.end(), value.begin(), value.end());
  return *this;
}

std::vector<uint8_t> EncodeMessage(const Message& message) {
  std::vector<uint8_t> out;
  out.reserve(kHeaderSize + message.body.size());
  out.push_back(uint8_t(message.type >> 8));
  out.push_back(uint8_t(message.type));
  out.push_back(uint8_t(message.request_id >> 24));
  out.push_back(uint8_t(message.request_id >> 16));
  out.push_back(uint8_t(message.request_id >> 8));
  out.push_back(uint8_t(message.request_id));
  uint32_t length = uint32_t(message.body.size());
  out.push_back(uint8_t(length >> 24));
  out.push_back(uint8_t(length >> 16));
  out.push_back(uint8_t(length >> 8));
  out.push_back(uint8_t(length));
  out.insert(out.end(), message.body.begin(), message.body.end());
  return out;
}

}  // namespace vlx

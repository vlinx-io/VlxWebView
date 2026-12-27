#include "dom_value.h"

#include <cstdlib>
#include <utility>

namespace vlx {
namespace {

// Node handles and context IDs are 64-bit integers, whereas CefValue only
// supports 32-bit int and double; serialize them as decimal strings over IPC.
int64_t ParseId(const CefString& text) {
  return std::strtoll(text.ToString().c_str(), nullptr, 10);
}

CefRefPtr<CefListValue> EncodeNode(const DomNodeRef& node) {
  CefRefPtr<CefListValue> list = CefListValue::Create();
  list->SetString(0, std::to_string(node.handle));
  list->SetInt(1, node.node_type);
  list->SetString(2, node.node_name);
  list->SetString(3, std::to_string(node.context_id));
  return list;
}

bool DecodeNode(CefRefPtr<CefListValue> list, DomNodeRef* node) {
  if (!list || list->GetSize() < 4) {
    return false;
  }
  node->handle = ParseId(list->GetString(0));
  node->node_type = list->GetInt(1);
  node->node_name = list->GetString(2).ToString();
  node->context_id = ParseId(list->GetString(3));
  return true;
}

void WriteNode(BodyWriter& writer, const DomNodeRef& node) {
  writer.I64(node.handle).I32(node.node_type).Str(node.node_name).I64(node.context_id);
}

void ReadNode(BodyReader& reader, DomNodeRef* node) {
  node->handle = reader.I64();
  node->node_type = reader.I32();
  node->node_name = reader.Str();
  node->context_id = reader.I64();
}

// Sanity cap on decoded list length to avoid unbounded allocation on malformed input.
constexpr int32_t kMaxListSize = 1000000;

}  // namespace

DomValue DomValue::None() {
  return DomValue{};
}

DomValue DomValue::Bool(bool value) {
  DomValue result;
  result.kind = DomKind::kBool;
  result.bool_value = value;
  return result;
}

DomValue DomValue::Int(int32_t value) {
  DomValue result;
  result.kind = DomKind::kInt;
  result.int_value = value;
  return result;
}

DomValue DomValue::Double(double value) {
  DomValue result;
  result.kind = DomKind::kDouble;
  result.double_value = value;
  return result;
}

DomValue DomValue::Str(std::string value) {
  DomValue result;
  result.kind = DomKind::kString;
  result.string_value = std::move(value);
  return result;
}

DomValue DomValue::Node(DomNodeRef node) {
  DomValue result;
  result.kind = DomKind::kNode;
  result.node = std::move(node);
  return result;
}

DomValue DomValue::NodeList(std::vector<DomNodeRef> nodes) {
  DomValue result;
  result.kind = DomKind::kNodeList;
  result.nodes = std::move(nodes);
  return result;
}

DomValue DomValue::StringList(std::vector<std::string> values) {
  DomValue result;
  result.kind = DomKind::kStringList;
  result.strings = std::move(values);
  return result;
}

DomValue DomValue::StringMap(std::vector<std::string> pairs) {
  DomValue result;
  result.kind = DomKind::kStringMap;
  result.strings = std::move(pairs);
  return result;
}

DomValue DomValue::Rect(double x, double y, double width, double height) {
  DomValue result;
  result.kind = DomKind::kRect;
  result.rect[0] = x;
  result.rect[1] = y;
  result.rect[2] = width;
  result.rect[3] = height;
  return result;
}

CefRefPtr<CefListValue> EncodeDomValue(const DomValue& value) {
  CefRefPtr<CefListValue> list = CefListValue::Create();
  list->SetInt(0, int(value.kind));
  switch (value.kind) {
    case DomKind::kNone:
      break;
    case DomKind::kBool:
      list->SetBool(1, value.bool_value);
      break;
    case DomKind::kInt:
      list->SetInt(1, value.int_value);
      break;
    case DomKind::kDouble:
      list->SetDouble(1, value.double_value);
      break;
    case DomKind::kString:
      list->SetString(1, value.string_value);
      break;
    case DomKind::kNode:
      list->SetList(1, EncodeNode(value.node));
      break;
    case DomKind::kNodeList: {
      CefRefPtr<CefListValue> nodes = CefListValue::Create();
      for (size_t i = 0; i < value.nodes.size(); i++) {
        nodes->SetList(i, EncodeNode(value.nodes[i]));
      }
      list->SetList(1, nodes);
      break;
    }
    case DomKind::kStringList:
    case DomKind::kStringMap: {
      CefRefPtr<CefListValue> strings = CefListValue::Create();
      for (size_t i = 0; i < value.strings.size(); i++) {
        strings->SetString(i, value.strings[i]);
      }
      list->SetList(1, strings);
      break;
    }
    case DomKind::kRect:
      for (int i = 0; i < 4; i++) {
        list->SetDouble(size_t(1 + i), value.rect[i]);
      }
      break;
    case DomKind::kXPath: {
      list->SetInt(1, value.int_value);
      list->SetDouble(2, value.double_value);
      list->SetString(3, value.string_value);
      list->SetBool(4, value.bool_value);
      CefRefPtr<CefListValue> nodes = CefListValue::Create();
      for (size_t i = 0; i < value.nodes.size(); i++) {
        nodes->SetList(i, EncodeNode(value.nodes[i]));
      }
      list->SetList(5, nodes);
      break;
    }
  }
  return list;
}

bool DecodeDomValue(CefRefPtr<CefListValue> list, DomValue* value) {
  if (!list || list->GetSize() < 1) {
    return false;
  }
  const int kind = list->GetInt(0);
  if (kind < int(DomKind::kNone) || kind > int(DomKind::kXPath)) {
    return false;
  }
  *value = DomValue{};
  value->kind = DomKind(kind);
  switch (value->kind) {
    case DomKind::kNone:
      return true;
    case DomKind::kBool:
      value->bool_value = list->GetBool(1);
      return true;
    case DomKind::kInt:
      value->int_value = list->GetInt(1);
      return true;
    case DomKind::kDouble:
      value->double_value = list->GetDouble(1);
      return true;
    case DomKind::kString:
      value->string_value = list->GetString(1).ToString();
      return true;
    case DomKind::kNode:
      return DecodeNode(list->GetList(1), &value->node);
    case DomKind::kNodeList: {
      CefRefPtr<CefListValue> nodes = list->GetList(1);
      const size_t count = nodes ? nodes->GetSize() : 0;
      value->nodes.reserve(count);
      for (size_t i = 0; i < count; i++) {
        DomNodeRef node;
        if (!DecodeNode(nodes->GetList(i), &node)) {
          return false;
        }
        value->nodes.push_back(std::move(node));
      }
      return true;
    }
    case DomKind::kStringList:
    case DomKind::kStringMap: {
      CefRefPtr<CefListValue> strings = list->GetList(1);
      const size_t count = strings ? strings->GetSize() : 0;
      value->strings.reserve(count);
      for (size_t i = 0; i < count; i++) {
        value->strings.push_back(strings->GetString(i).ToString());
      }
      return true;
    }
    case DomKind::kRect:
      for (int i = 0; i < 4; i++) {
        value->rect[i] = list->GetDouble(size_t(1 + i));
      }
      return true;
    case DomKind::kXPath: {
      value->int_value = list->GetInt(1);
      value->double_value = list->GetDouble(2);
      value->string_value = list->GetString(3).ToString();
      value->bool_value = list->GetBool(4);
      CefRefPtr<CefListValue> nodes = list->GetList(5);
      const size_t count = nodes ? nodes->GetSize() : 0;
      value->nodes.reserve(count);
      for (size_t i = 0; i < count; i++) {
        DomNodeRef node;
        if (!DecodeNode(nodes->GetList(i), &node)) {
          return false;
        }
        value->nodes.push_back(std::move(node));
      }
      return true;
    }
  }
  return false;
}

void WriteDomValue(BodyWriter& writer, const DomValue& value) {
  writer.U8(uint8_t(value.kind));
  switch (value.kind) {
    case DomKind::kNone:
      break;
    case DomKind::kBool:
      writer.U8(value.bool_value ? 1 : 0);
      break;
    case DomKind::kInt:
      writer.I32(value.int_value);
      break;
    case DomKind::kDouble:
      writer.F64(value.double_value);
      break;
    case DomKind::kString:
      writer.Str(value.string_value);
      break;
    case DomKind::kNode:
      WriteNode(writer, value.node);
      break;
    case DomKind::kNodeList:
      writer.I32(int32_t(value.nodes.size()));
      for (const DomNodeRef& node : value.nodes) {
        WriteNode(writer, node);
      }
      break;
    case DomKind::kStringList:
    case DomKind::kStringMap:
      writer.I32(int32_t(value.strings.size()));
      for (const std::string& text : value.strings) {
        writer.Str(text);
      }
      break;
    case DomKind::kRect:
      for (double part : value.rect) {
        writer.F64(part);
      }
      break;
    case DomKind::kXPath:
      writer.I32(value.int_value).F64(value.double_value).Str(value.string_value)
          .U8(value.bool_value ? 1 : 0).I32(int32_t(value.nodes.size()));
      for (const DomNodeRef& node : value.nodes) {
        WriteNode(writer, node);
      }
      break;
  }
}

bool ReadDomValue(BodyReader& reader, DomValue* value) {
  const uint8_t kind = reader.U8();
  if (!reader.ok() || kind > uint8_t(DomKind::kXPath)) {
    return false;
  }
  *value = DomValue{};
  value->kind = DomKind(kind);
  switch (value->kind) {
    case DomKind::kNone:
      break;
    case DomKind::kBool:
      value->bool_value = reader.U8() != 0;
      break;
    case DomKind::kInt:
      value->int_value = reader.I32();
      break;
    case DomKind::kDouble:
      value->double_value = reader.F64();
      break;
    case DomKind::kString:
      value->string_value = reader.Str();
      break;
    case DomKind::kNode:
      ReadNode(reader, &value->node);
      break;
    case DomKind::kNodeList: {
      const int32_t count = reader.I32();
      if (count < 0 || count > kMaxListSize) {
        return false;
      }
      value->nodes.resize(size_t(count));
      for (int32_t i = 0; i < count; i++) {
        ReadNode(reader, &value->nodes[size_t(i)]);
      }
      break;
    }
    case DomKind::kStringList:
    case DomKind::kStringMap: {
      const int32_t count = reader.I32();
      if (count < 0 || count > kMaxListSize) {
        return false;
      }
      value->strings.reserve(size_t(count));
      for (int32_t i = 0; i < count; i++) {
        value->strings.push_back(reader.Str());
      }
      break;
    }
    case DomKind::kRect:
      for (double& part : value->rect) {
        part = reader.F64();
      }
      break;
    case DomKind::kXPath: {
      value->int_value = reader.I32();
      value->double_value = reader.F64();
      value->string_value = reader.Str();
      value->bool_value = reader.U8() != 0;
      const int32_t count = reader.I32();
      if (count < 0 || count > kMaxListSize) {
        return false;
      }
      value->nodes.resize(size_t(count));
      for (int32_t i = 0; i < count; i++) {
        ReadNode(reader, &value->nodes[size_t(i)]);
      }
      break;
    }
  }
  return reader.ok();
}

}  // namespace vlx

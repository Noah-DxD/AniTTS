#include <onnxruntime_cxx_api.h>

#include <chrono>
#include <cmath>
#include <fstream>
#include <iostream>
#include <limits>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using Clock = std::chrono::steady_clock;

double elapsed_ms(Clock::time_point start) {
    return std::chrono::duration<double, std::milli>(Clock::now() - start).count();
}

size_t static_elements(const std::vector<int64_t>& shape) {
    size_t result = 1;
    for (auto dim : shape) {
        if (dim <= 0 || static_cast<uint64_t>(dim) > std::numeric_limits<size_t>::max() / result) {
            throw std::runtime_error("Expected a bounded static input");
        }
        result *= static_cast<size_t>(dim);
    }
    return result;
}

void read_fixture(const char* path, std::vector<float>& values) {
    std::ifstream input(path, std::ios::binary);
    if (!input.read(reinterpret_cast<char*>(values.data()), values.size() * sizeof(float)) ||
        input.peek() != std::char_traits<char>::eof()) {
        throw std::runtime_error("Fixture must match the first FLOAT input exactly");
    }
}
}

int main(int argc, char** argv) {
    if (argc < 5 || argc > 6) {
        std::cerr << "Usage: decoder_probe MODEL cpu|QNN_BACKEND.so OUTPUT_STEM hybrid|strict [FIRST_TENSOR_F32]\n";
        return 2;
    }
    try {
        const std::string backend = argv[2], output = argv[3], mode = argv[4];
        if (mode != "hybrid" && mode != "strict") throw std::runtime_error("Invalid placement mode");
        for (const auto& provider : Ort::GetAvailableProviders()) std::cout << "available=" << provider << '\n';
        Ort::Env env(ORT_LOGGING_LEVEL_WARNING, "decoder-probe");
        Ort::SessionOptions options;
        options.SetIntraOpNumThreads(4);
        options.SetInterOpNumThreads(1);
        options.EnableProfiling(output.c_str());
        if (backend != "cpu") {
            if (mode == "strict") options.AddConfigEntry("session.disable_cpu_ep_fallback", "1");
            options.AppendExecutionProvider("QNN", {
                {"backend_path", backend}, {"profiling_level", "detailed"}, {"profiling_file_path", output + ".qnn.csv"}
            });
        }

        const auto opened = Clock::now();
        Ort::Session session(env, argv[1], options);
        std::cout << "session_ms=" << elapsed_ms(opened) << " mode=" << mode << '\n';
        Ort::AllocatorWithDefaultOptions allocator;
        const auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
        const auto input_count = session.GetInputCount();
        const auto output_count = session.GetOutputCount();
        if (input_count == 0 || output_count == 0) throw std::runtime_error("Graph has no IO");
        std::vector<Ort::AllocatedStringPtr> names;
        std::vector<const char*> input_names, output_names;
        std::vector<std::vector<float>> values(input_count);
        std::vector<Ort::Value> tensors;
        for (size_t i = 0; i < input_count; ++i) {
            names.push_back(session.GetInputNameAllocated(i, allocator));
            const auto type_info = session.GetInputTypeInfo(i);
            const auto tensor_info = type_info.GetTensorTypeAndShapeInfo();
            if (tensor_info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                throw std::runtime_error("Only FLOAT inputs are supported by this decoder probe");
            }
            const auto shape = tensor_info.GetShape();
            values[i].resize(static_elements(shape));
            if (i == 0) {
                if (argc == 6) read_fixture(argv[5], values[i]);
                else for (size_t j = 0; j < values[i].size(); ++j) values[i][j] = std::sin(j * 0.075f) * 0.125f;
            }
            input_names.push_back(names.back().get());
            tensors.push_back(Ort::Value::CreateTensor<float>(memory, values[i].data(), values[i].size(),
                                                             shape.data(), shape.size()));
            std::cout << "input=" << input_names.back() << " elements=" << values[i].size() << '\n';
        }
        for (size_t i = 0; i < output_count; ++i) {
            names.push_back(session.GetOutputNameAllocated(i, allocator));
            output_names.push_back(names.back().get());
        }

        for (int pass = 0; pass < 3; ++pass) {
            const auto start = Clock::now();
            auto results = session.Run(Ort::RunOptions{nullptr}, input_names.data(), tensors.data(), tensors.size(),
                                       output_names.data(), output_names.size());
            const auto ms = elapsed_ms(start);
            const auto info = results.front().GetTensorTypeAndShapeInfo();
            if (info.GetElementType() != ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
                throw std::runtime_error("Expected FLOAT waveform");
            }
            const auto count = info.GetElementCount();
            const auto* waveform = results.front().GetTensorData<float>();
            double energy = 0;
            for (size_t i = 0; i < count; ++i) {
                if (!std::isfinite(waveform[i])) throw std::runtime_error("Non-finite decoder sample");
                energy += static_cast<double>(waveform[i]) * waveform[i];
            }
            if (count == 0 || energy == 0) throw std::runtime_error("Decoder returned no audio");
            std::ofstream audio(output + "-" + std::to_string(pass) + ".f32", std::ios::binary);
            if (!audio.write(reinterpret_cast<const char*>(waveform), count * sizeof(float))) {
                throw std::runtime_error("Could not save decoder output");
            }
            std::cout << "pass=" << pass << " ms=" << ms << " samples=" << count
                      << " rms=" << std::sqrt(energy / count) << std::endl;
        }
        const auto profile = session.EndProfilingAllocated(allocator);
        std::cout << "profile=" << profile.get() << '\n';
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}

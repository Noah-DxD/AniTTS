param(
    [Parameter(Mandatory)] [string] $Source,
    [Parameter(Mandatory)] [string] $Build,
    [Parameter(Mandatory)] [string] $Ndk,
    [Parameter(Mandatory)] [string] $VulkanHeaders,
    [Parameter(Mandatory)] [string] $SpirvHeaders,
    [string] $CMake = 'cmake',
    [string] $Ninja = 'ninja',
    [int] $Jobs = 4
)

$ErrorActionPreference = 'Stop'

if (-not (Get-Command cl -ErrorAction SilentlyContinue)) {
    throw 'Start the Visual Studio x64 developer PowerShell to build the host shader generator.'
}

$prefix = Join-Path $Build 'spirv-prefix'
$spirvBuild = Join-Path $Build 'spirv-build'
$ninjaExe = (Get-Command $Ninja).Source
& $CMake -S $SpirvHeaders -B $spirvBuild -G Ninja "-DCMAKE_MAKE_PROGRAM=$ninjaExe" `
    -DSPIRV_HEADERS_ENABLE_TESTS=OFF -DSPIRV_HEADERS_ENABLE_INSTALL=ON
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $CMake --install $spirvBuild --prefix $prefix
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$spirvConfig = Get-ChildItem -LiteralPath $prefix -Filter SPIRV-HeadersConfig.cmake -Recurse | Select-Object -First 1
if (-not $spirvConfig) { throw 'SPIRV-Headers did not install its CMake package.' }

$ndkHost = Join-Path $Ndk 'toolchains/llvm/prebuilt/windows-x86_64'
$vulkanLibrary = Join-Path $ndkHost 'sysroot/usr/lib/aarch64-linux-android/29/libvulkan.so'
$vulkanInclude = Join-Path $VulkanHeaders 'include'
$spirvInclude = Join-Path $prefix 'include'
$shaderCompiler = Join-Path $Ndk 'shader-tools/windows-x86_64/glslc.exe'
$toolchain = Join-Path $Ndk 'build/cmake/android.toolchain.cmake'

& $CMake -S $Source -B $Build -G Ninja "-DCMAKE_MAKE_PROGRAM=$ninjaExe" `
    "-DCMAKE_TOOLCHAIN_FILE=$toolchain" -DCMAKE_BUILD_TYPE=Release -DANDROID_ABI=arm64-v8a `
    -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DBUILD_SHARED_LIBS=OFF `
    -DGGML_NATIVE=OFF '-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod' -DGGML_OPENMP=OFF -DGGML_VULKAN=ON `
    "-DVulkan_LIBRARY=$vulkanLibrary" "-DVulkan_INCLUDE_DIR=$vulkanInclude" `
    "-DVulkan_GLSLC_EXECUTABLE=$shaderCompiler" "-DSPIRV-Headers_DIR=$($spirvConfig.DirectoryName)" `
    "-DCMAKE_CXX_FLAGS=-I`"$spirvInclude`""
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $CMake --build $Build --target speech-cli --parallel $Jobs
exit $LASTEXITCODE

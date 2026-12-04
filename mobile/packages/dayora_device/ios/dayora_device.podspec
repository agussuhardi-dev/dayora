Pod::Spec.new do |s|
  s.name             = 'dayora_device'
  s.version          = '1.0.0'
  s.summary          = 'Dayora device services'
  s.homepage         = 'https://dayora.mocking.my.id'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Dayora' => 'dayora' }
  s.source           = { :path => '.' }
  s.source_files     = 'dayora_device/Sources/dayora_device/**/*.swift'
  s.dependency 'Flutter'
  s.platform         = :ios, '16.0'
  s.swift_version    = '5.0'
  s.frameworks       = 'HealthKit'
end
